package io.github.bearinmindcat.visionscaling.client;

import com.inductiveautomation.factorypmi.application.FPMIWindow;
import com.inductiveautomation.factorypmi.application.VisionDesktop;
import com.inductiveautomation.factorypmi.application.components.template.TemplateHolder;
import com.inductiveautomation.factorypmi.application.components.util.FPMILayout;
import com.inductiveautomation.factorypmi.application.components.util.FPMI_LC;
import java.awt.AWTEvent;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Frame;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.geom.Rectangle2D;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import javax.swing.AbstractButton;
import javax.swing.Icon;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.border.Border;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps numbers and labels whole when Vision draws a window smaller than its design size.
 *
 * <p>Vision's layout (FPMILayout) shrinks each component's box and font together, rounding the font to a whole
 * point size, but never the component's border. Ignition's look and feel gives a text field 8 px of border and
 * margin in height, so at half screen a 12 px value box has 4 px left for 11 px of text and only the middle of the
 * digits shows; labels whose font was rounded up end in "...".
 *
 * <p>After Vision lays a component out (it is resized, or its font, text or value changes), this gives a text
 * field a border whose margins shrink with the box, and gives text fields, labels and buttons the exact
 * (fractional) font size, shrunk until the text fits the room it has.
 *
 * <p>Vision re-applies its own rounded font on every layout pass, but only when the rounded size differs from the
 * component's current one (FPMILayout.scaleFont). So the chosen size is also written into the component's font
 * ratios, and Vision's next pass arrives at the same size and leaves the font alone (changing only the font made
 * the two undo each other in a loop). The original ratios are kept and restored at design size. Components at
 * (nearly) their design size are left exactly as Vision draws them; only Vision client windows are touched, and
 * nothing is saved to the project.
 */
public final class FitText {

    private static final Logger LOG = LoggerFactory.getLogger("VisionScalingFix");

    /** Below this fraction of its design height a component counts as shrunk; at or above it Vision's own look stays. */
    static final double SHRUNK = 0.97;
    private static final float MIN_FONT = 2f;
    private static final float STEP = 0.25f;
    static final Color LINE = new Color(0xB4, 0xB9, 0xBE);
    /** Text drawn smaller than this (points) gets a tooltip showing it at a readable size ("Read tiny text"). */
    private static final float TINY = 7f;
    /** Labels and buttons don't shrink below this fraction of Vision's own font size; past it they end in "...". */
    private static final float LABEL_FLOOR = 0.75f;

    private static AWTEventListener listener;
    private static final KeyEventDispatcher HOTKEY = e -> {
        // Ctrl+Period opens the settings window.
        if (e.getID() == KeyEvent.KEY_PRESSED && e.getKeyCode() == KeyEvent.VK_PERIOD && e.isControlDown()
                && !e.isShiftDown() && !e.isAltDown() && !e.isMetaDown()) {
            SettingsDialog.open();
            return true;
        }
        return false;
    };
    private static final Runnable ON_CHANGE = () -> SwingUtilities.invokeLater(FitText::refresh);
    /** Per component: Vision's own font ratios, the border it had, and the last state fitted. */
    private static final Map<JComponent, State> states = new WeakHashMap<>();
    private static final Set<JComponent> pending = Collections.newSetFromMap(new WeakHashMap<>());
    /** Template instances whose frame has scaled insets while they are small, with the border they had. */
    private static final Map<JComponent, Border> holderFrames = new WeakHashMap<>();
    private static boolean scheduled;
    private static boolean applying;

    private static final PropertyChangeListener WATCHER = event -> {
        if (!applying && event.getSource() instanceof JComponent) {
            queue((JComponent) event.getSource());
        }
    };

    private static final class State {
        final float ratioX;
        final float ratioY;
        Border border;           // the border Vision gave a text field, while ours replaces it
        Insets margin;           // a button's own margin, while a scaled one replaces it
        boolean tip;             // the tooltip is ours ("Read tiny text")
        Border outer;            // a spinner's own frame, while a scaled one replaces it
        Border editor;           // a spinner's editor panel border, while it has none
        Icon icon;               // a check box's or radio button's own icon (null: the look and feel's box)
        Icon disabledIcon;       // ... and its own disabled icons
        Icon disabledSelectedIcon;
        boolean iconSaved;       // ... while a scaled one replaces them
        String key;              // width, height, text and font size last fitted
        String size;             // width, height and text of the last fit (loop breaker)
        long windowStart;        // loop breaker: same-size refits counted per second
        int fitsInWindow;
        long pausedUntil;
        Boolean bare;            // a value box drawn without a border (nothing to replace)
        double tolerance;        // how much taller than its room the text line was at design size (0: not known yet)

        State(float ratioX, float ratioY) {
            this.ratioX = ratioX;
            this.ratioY = ratioY;
        }
    }

    private FitText() {
    }

    public static synchronized void install() {
        if (Boolean.getBoolean("visionscaling.disabled")) {
            LOG.info("Vision Scaling Fix is turned off (-Dvisionscaling.disabled=true).");
            return;
        }
        if (listener != null) {
            return;
        }
        listener = event -> {
            try {
                int id = event.getID();
                if (id == ComponentEvent.COMPONENT_RESIZED || id == ComponentEvent.COMPONENT_SHOWN) {
                    Object source = event.getSource();
                    if (source instanceof Window) {
                        // The desktop stops getting resize events once it's at its minimum, but its window doesn't.
                        MinimumSize.scan((Window) source);
                    } else if (source instanceof JComponent) {
                        if (source instanceof FPMIWindow) {
                            ClientScale.schedule((VisionDesktop) SwingUtilities.getAncestorOfClass(VisionDesktop.class, (FPMIWindow) source));
                        }
                        queue((JComponent) source);
                    }
                }
            } catch (Throwable t) {
                LOG.debug("Event handling failed", t);
            }
        };
        Toolkit.getDefaultToolkit().addAWTEventListener(listener, AWTEvent.COMPONENT_EVENT_MASK);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(HOTKEY);
        Settings.addListener(ON_CHANGE);
        SwingUtilities.invokeLater(() -> {
            try {
                LafText.apply(Settings.on(Settings.Fix.ENABLED));
            } catch (Throwable t) {
                LOG.debug("Could not set the look and feel's text scaling", t);
            }
            try {
                MinimumSize.scanAll();
            } catch (Throwable t) {
                LOG.debug("Could not lower the minimum size", t);
            }
        });
        LOG.info("Vision Scaling Fix installed.");
    }

    public static synchronized void uninstall() {
        if (listener == null) {
            return;
        }
        Toolkit.getDefaultToolkit().removeAWTEventListener(listener);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(HOTKEY);
        Settings.removeListener(ON_CHANGE);
        listener = null;
        SwingUtilities.invokeLater(FitText::restoreAll);
        LOG.info("Vision Scaling Fix removed.");
    }

    /** Collects components and fits them once, after the layout pass that changed them (on the event thread). */
    /** A component's Vision layout constraints, or null for parts Vision doesn't lay out (inside a table, ...). */
    static FPMI_LC constraints(JComponent c) {
        Object lc = c.getClientProperty(FPMILayout.LAYOUT_CONSTRAINTS);
        return lc instanceof FPMI_LC ? (FPMI_LC) lc : null;
    }

    private static void queue(JComponent c) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> queue(c));
            return;
        }
        pending.add(c);
        if (!scheduled) {
            scheduled = true;
            SwingUtilities.invokeLater(FitText::drain);
        }
    }

    private static void drain() {
        scheduled = false;
        List<JComponent> batch = new ArrayList<>(pending);
        pending.clear();
        for (JComponent c : batch) {
            try {
                fit(c);
            } catch (Throwable t) {
                LOG.debug("Could not fit {}", c.getName(), t);
            }
        }
    }

    static void fit(JComponent c) {
        int w = c.getWidth();
        int h = c.getHeight();
        if (w <= 0 || h <= 0 || c.getFont() == null) {
            return;
        }
        if (InnerParts.handles(c)) {
            InnerParts.fit(c);
            return;
        }
        if (c instanceof TemplateHolder) {
            holderFrame(c);
            return;
        }
        // A spinner is a value box with arrows: its number sits in an inner text field.
        boolean field = c instanceof JTextField || c instanceof JSpinner;
        if (!field && !(c instanceof JLabel) && !(c instanceof AbstractButton)) {
            return;
        }
        Settings.Fix kind = field ? Settings.Fix.FIELDS : c instanceof JLabel ? Settings.Fix.LABELS : Settings.Fix.BUTTONS;
        if (!Settings.on(kind)) {
            release(c);
            return;
        }
        String text = text(c);
        boolean box = c instanceof JCheckBox || c instanceof JRadioButton;
        // HTML wraps instead of ending in "..."; empty text has nothing to fit (a check box's box still shrinks).
        boolean textFit = field || !(text == null || text.isEmpty() || text.regionMatches(true, 0, "<html", 0, 5));
        if (!textFit && !box) {
            return;
        }
        if (SwingUtilities.getAncestorOfClass(FPMIWindow.class, c) == null) {
            return;
        }
        FPMI_LC lc = constraints(c);
        if (lc == null || lc.getFontRatioX() == null || lc.getFontRatioY() == null
                || Boolean.TRUE.equals(lc.getDisableFontScale())) {
            return;  // Vision doesn't scale this component's font.
        }
        Rectangle2D design = FPMILayout.getPreferredBounds(c);
        if (design == null || design.getHeight() <= 0) {
            return;
        }
        State state = states.get(c);
        if (state == null) {
            state = new State(lc.getFontRatioX(), lc.getFontRatioY());
            states.put(c, state);
            c.addPropertyChangeListener("font", WATCHER);
            c.addPropertyChangeListener("text", WATCHER);
            c.addPropertyChangeListener("value", WATCHER);
        }
        String key = w + "x" + h + "|" + c.getFont().getSize2D() + "|" + text;
        if (key.equals(state.key)) {
            return;  // Nothing changed since the last fit.
        }
        long now = System.currentTimeMillis();
        if (now < state.pausedUntil) {
            return;
        }
        String size = w + "x" + h + "|" + text;
        if (!size.equals(state.size)) {
            // A new size or text is normal (the window is being resized): not a loop.
            state.size = size;
            state.fitsInWindow = 0;
            state.windowStart = now;
        } else {
            if (now - state.windowStart > 1000) {
                state.windowStart = now;
                state.fitsInWindow = 0;
            }
            if (++state.fitsInWindow > 5) {
                // Something keeps changing it back at the same size (a script, a styles table): pause, then retry.
                state.pausedUntil = now + 5000;
                LOG.debug("Pausing fits for {}: changed back too often", c.getName());
                javax.swing.Timer retry = new javax.swing.Timer(5100, e -> {
                    State st = states.get(c);
                    if (st != null) {
                        st.key = null;
                        st.size = null;
                    }
                    queue(c);
                });
                retry.setRepeats(false);
                retry.start();
                return;
            }
        }
        // Vision's font arithmetic uses the fractional layout bounds, not the whole-pixel size.
        Rectangle2D bounds = FPMILayout.getBounds(c);
        double bw = bounds != null && bounds.getWidth() > 0 ? bounds.getWidth() : w;
        double bh = bounds != null && bounds.getHeight() > 0 ? bounds.getHeight() : h;
        double scale = bh / design.getHeight();
        applying = true;
        try {
            if (scale >= SHRUNK) {
                restore(c, lc, state);
            } else {
                shrink(c, lc, state, field, textFit, text, w, h, bw, bh, design.getHeight());
            }
            state.key = w + "x" + h + "|" + c.getFont().getSize2D() + "|" + text(c);
        } finally {
            applying = false;
        }
    }

    /**
     * A template instance framed by Ignition's FieldBorder (the look and feel's text-field frame) or plain padding
     * keeps that frame's pixels while it shrinks, and the template inside gets only what is left: a 22 px Comms
     * instance left its value box 14 px, and Vision cut the digits. While the instance is shrunk the frame keeps its
     * look with insets scaled with it; at design size it gets its own back. Borders that draw lines (line, bevel,
     * titled) are left as they are: their insets are their drawing.
     */
    private static void holderFrame(JComponent c) {
        Border saved = holderFrames.get(c);
        Border now = c.getBorder();
        if (saved != null && now != saved && !(now instanceof ScaledBorder)) {
            saved = null;  // The project set another border (a binding): start over with that one.
            holderFrames.remove(c);
        }
        Border own = saved != null ? saved : now;
        double sx = 1;
        double sy = 1;
        Rectangle2D design = FPMILayout.getPreferredBounds(c);
        if (design != null && design.getWidth() > 0 && design.getHeight() > 0) {
            Rectangle2D b = FPMILayout.getBounds(c);
            sx = (b != null && b.getWidth() > 0 ? b.getWidth() : c.getWidth()) / design.getWidth();
            sy = (b != null && b.getHeight() > 0 ? b.getHeight() : c.getHeight()) / design.getHeight();
        }
        boolean on = Settings.on(Settings.Fix.FIELDS) && SwingUtilities.getAncestorOfClass(FPMIWindow.class, c) != null;
        boolean padding = own != null && (own.getClass().getName().endsWith(".FieldBorder") || own.getClass() == EmptyBorder.class);
        if (!on || !padding || Math.min(sx, sy) >= SHRUNK) {
            if (saved != null) {
                holderFrames.remove(c);
                if (now != saved) {
                    c.setBorder(saved);
                }
            }
            return;
        }
        Insets oi = own.getBorderInsets(c);
        if (oi == null || oi.top + oi.left + oi.bottom + oi.right == 0) {
            return;
        }
        Insets si = new Insets(Math.max(1, (int) Math.round(oi.top * Math.min(1, sy))), Math.max(1, (int) Math.round(oi.left * Math.min(1, sx))),
                Math.max(1, (int) Math.round(oi.bottom * Math.min(1, sy))), Math.max(1, (int) Math.round(oi.right * Math.min(1, sx))));
        holderFrames.put(c, own);
        if (!(now instanceof ScaledBorder && ((ScaledBorder) now).insets.equals(si))) {
            Debug.log("template frame %s insets %s -> %s", c.getName(), oi, si);
            c.setBorder(new ScaledBorder(own, si));
        }
    }

    private static void shrink(JComponent c, FPMI_LC lc, State state, boolean field, boolean textFit, String text, int w, int h,
                               double bw, double bh, double designHeight) {
        JComponent host = host(c);
        if (state.bare == null) {
            Border own = host.getBorder();
            Insets oi = own == null ? null : own.getBorderInsets(host);
            state.bare = oi == null || (oi.top == 0 && oi.left == 0 && oi.bottom == 0 && oi.right == 0);
        }
        if (state.tolerance == 0) {
            state.tolerance = tolerance(c, host, designHeight);
        }
        // A value box drawn without a border keeps it that way: there is no look-and-feel frame to make room in, and
        // a line around it changed its look (the Comms screen's percent boxes).
        if (field && !(host == c && state.bare)) {
            if (state.border == null) {
                state.border = host.getBorder();
            }
            int pad = (int) Math.round(3 * (bh / designHeight));
            if (host == c && textFit) {
                // The padding goes before the number: a box whose digits the design lets fill it (the Comms screen's
                // percent boxes, 14 px tall inside a frame that keeps its pixels) gives up its padding before its
                // number is drawn smaller than Vision's own size for it.
                float vision = (float) Math.max(MIN_FONT, Math.min(state.ratioX * bw, state.ratioY * bh));
                Font at = c.getFont().deriveFont(vision);
                while (pad > 0 && !fits(c, at, text, (int) Math.floor((h - 2 * (1 + pad)) * Math.max(1, state.tolerance)),
                        w - 2 * (pad + 2) - iconWidth(c))) {
                    pad--;
                }
            }
            if (host == c) {
                Border ours = new CompoundBorder(new LineBorder(LINE, 1), new EmptyBorder(pad, pad + 1, pad, pad + 1));
                if (!(c.getBorder() instanceof CompoundBorder && ((CompoundBorder) c.getBorder()).getInsideBorder() instanceof EmptyBorder
                        && Objects.equals(c.getBorder().getBorderInsets(c), ours.getBorderInsets(c)))) {
                    c.setBorder(ours);
                }
            } else {
                // A spinner draws its own frame around the text field (8 px of it in Ignition's look and feel). Like a
                // value box, it gets a 1 px line instead while it is small, and the text field's padding shrinks.
                if (state.outer == null) {
                    state.outer = c.getBorder();
                }
                if (!(c.getBorder() instanceof LineBorder)) {
                    c.setBorder(new LineBorder(LINE, 1));
                }
                JComponent editor = ((JSpinner) c).getEditor();
                if (state.editor == null && editor.getBorder() != null && !(editor.getBorder() instanceof EmptyBorder
                        && editor.getBorder().getBorderInsets(editor).top == 0)) {
                    state.editor = editor.getBorder();
                    editor.setBorder(new EmptyBorder(0, 0, 0, 0));
                }
                // Lay the spinner out now, so the text field's new size is measured below.
                c.doLayout();
                editor.doLayout();
                Border ours = new EmptyBorder(pad, pad + 1, pad, pad + 1);
                if (!(host.getBorder() instanceof EmptyBorder && Objects.equals(host.getBorder().getBorderInsets(host), ours.getBorderInsets(host)))) {
                    host.setBorder(ours);
                }
            }
        }
        if (c instanceof AbstractButton && (state.border != null || c.getBorder() != null)) {
            // Ignition's look and feel keeps 6 px of button border on every side at any size; a 21 px button has
            // 9 px left for its text. Paint the same border, but with insets that shrink with the button.
            if (state.border == null) {
                state.border = c.getBorder();
            }
            double sc = Math.min(1, bh / designHeight);
            Insets oi = state.border.getBorderInsets(c);
            Insets si = new Insets(Math.max(1, (int) Math.round(oi.top * sc)), Math.max(1, (int) Math.round(oi.left * sc)),
                    Math.max(1, (int) Math.round(oi.bottom * sc)), Math.max(1, (int) Math.round(oi.right * sc)));
            if (!(c.getBorder() instanceof ScaledBorder && ((ScaledBorder) c.getBorder()).insets.equals(si))) {
                c.setBorder(new ScaledBorder(state.border, si, sc));
            }
        }
        if (c instanceof AbstractButton) {
            AbstractButton b = (AbstractButton) c;
            if (state.margin == null) {
                state.margin = b.getMargin();
            }
            if (state.margin != null) {
                double sc = Math.min(1, bh / designHeight);
                Insets m = state.margin;
                Insets scaled = new Insets((int) Math.round(m.top * sc), (int) Math.round(m.left * sc),
                        (int) Math.round(m.bottom * sc), (int) Math.round(m.right * sc));
                if (!scaled.equals(b.getMargin())) {
                    b.setMargin(scaled);
                }
            }
        }
        if (c instanceof JCheckBox || c instanceof JRadioButton) {
            // The box (or circle) keeps its pixel size in Vision: in a small client it stays full size beside the
            // shrunk text, or pushes the text out. It shrinks with the button: the look and feel's box is drawn by
            // a hidden button of the same state (BoxIcon), a button's own icon through a scaled Graphics.
            AbstractButton b = (AbstractButton) c;
            if (!state.iconSaved) {
                state.icon = b.getIcon();
                state.disabledIcon = b.getDisabledIcon();
                state.disabledSelectedIcon = b.getDisabledSelectedIcon();
                state.iconSaved = true;
            }
            double sc = Math.min(1, bh / designHeight);
            Icon now = b.getIcon();
            Icon next = null;
            if (state.icon == null) {
                Icon placeholder = defaultIcon(b);
                if (placeholder != null && !(now instanceof BoxIcon && Math.abs(((BoxIcon) now).scale - sc) < 0.01)) {
                    int iw = placeholder.getIconWidth();
                    int ih = placeholder.getIconHeight();
                    if (placeholder instanceof javax.swing.plaf.synth.SynthIcon && b.getUI() instanceof javax.swing.plaf.synth.SynthUI) {
                        javax.swing.plaf.synth.SynthContext context = ((javax.swing.plaf.synth.SynthUI) b.getUI()).getContext(b);
                        iw = ((javax.swing.plaf.synth.SynthIcon) placeholder).getIconWidth(context);
                        ih = ((javax.swing.plaf.synth.SynthIcon) placeholder).getIconHeight(context);
                    }
                    next = new BoxIcon(b instanceof JRadioButton, sc, iw, ih);
                }
            } else if (!(now instanceof ScaledIcon && ((ScaledIcon) now).base == state.icon && Math.abs(((ScaledIcon) now).scale - sc) < 0.01)) {
                next = new ScaledIcon(state.icon, sc);
            }
            if (next != null) {
                b.setIcon(next);
                // The box shows its disabled look itself; a disabled icon made from it would grey it twice.
                b.setDisabledIcon(state.icon == null ? next : (state.disabledIcon == null ? null : new ScaledIcon(state.disabledIcon, sc)));
                b.setDisabledSelectedIcon(state.icon == null ? next : (state.disabledSelectedIcon == null ? null : new ScaledIcon(state.disabledSelectedIcon, sc)));
            }
        }
        if (!textFit) {
            return;
        }
        // Vision's size before rounding: the smaller of the width and height ratios (FPMILayout.scaleFont).
        float size = (float) Math.max(MIN_FONT, Math.min(state.ratioX * bw, state.ratioY * bh));
        Insets in = host.getInsets();
        // A button's text is centered and may run over its padding (Vision's own size does), so only keep it
        // inside the button itself; fields and labels keep their text inside their insets.
        int room = c instanceof AbstractButton ? h - 2 : host.getHeight() - in.top - in.bottom;
        // Text the design itself squeezed (a bold 25 number in a 28 px box: its line is taller than the box, but its
        // digits show) may stay squeezed as much: fitting it strictly halved the Comms screen's numbers.
        room = (int) Math.floor(room * Math.max(1, state.tolerance));
        int widthRoom = host.getWidth() - in.left - in.right - iconWidth(c);
        Font base = c.getFont();
        // Value boxes shrink as far as it takes (a number must show whole); labels and buttons only to 75 % of
        // Vision's own size, and past that end in "..." as Vision does, with the whole text on hover.
        float floor = field ? MIN_FONT : Math.max(MIN_FONT, size * LABEL_FLOOR);
        while (size > floor && !fits(host, base.deriveFont(size), text, room, widthRoom)) {
            size -= STEP;
        }
        boolean cut = !field && text != null && textWidth(c, base.deriveFont(size), text) > widthRoom - 1;
        // Off the half-point: Vision rounds ratio x bounds (Math.round) and compares it with the font's whole size
        // ((int) (size + 0.5)); right at x.5 float error could make the two disagree.
        float frac = size - (float) Math.floor(size);
        if (frac > 0.48f && frac < 0.52f) {
            size -= 0.03f;
        }
        Debug.log("fit %s '%s' %dx%d insets %s room %d widthRoom %d size %.2f host %dx%d cut %s", c.getClass().getSimpleName(), text, w, h, in, room, widthRoom, size, host.getWidth(), host.getHeight(), cut);
        tooltip(c, state, (size < TINY || cut) && Settings.on(Settings.Fix.HOVER) ? text : null);
        // Vision's next layout pass then computes the same (rounded) size and keeps this font.
        lc.setFontRatioX((float) (size / bw));
        lc.setFontRatioY((float) (size / bh));
        if (Math.abs(base.getSize2D() - size) > 0.01f) {
            c.setFont(base.deriveFont(size));
        }
        if (host != c && (host.getFont() == null || Math.abs(host.getFont().getSize2D() - size) > 0.01f)) {
            host.setFont(base.deriveFont(size));
        }
        boolean plainButton = c instanceof AbstractButton && !(c instanceof JCheckBox || c instanceof JRadioButton);
        if ((c instanceof JLabel || plainButton) && !field && text != null && !text.regionMatches(true, 0, "<html", 0, 5)) {
            // Ask the label's own UI at the font it now has: Ignition's look and feel measures text its own way, and
            // at 125 % display scaling a label whose text measured 2 px short of its width still asked for 4 px more
            // than it had and ended in "..." ("Lead Pump Sta..."). Shrink on in the same steps until the UI is
            // satisfied (or the 75 % floor, where "..." and the hover text take over as before).
            // The look and feel only knows its own text width once the label has painted at the new font (right after
            // the font is set it asked for no extra room; two seconds later, 6 px more), so check again shortly after.
            // Buttons too: a title-bar tab measured to fit at 200 % display scaling still ended in "..." there.
            JComponent l = c;
            uiFit(l, lc, state, text, floor, bw, bh, w, h);
            for (int delay : new int[] {400, 2000}) {
                javax.swing.Timer again = new javax.swing.Timer(delay, e -> {
                    if (l.isShowing() && l.getWidth() == w && l.getHeight() == h && text.equals(text(l))) {
                        boolean was = applying;
                        applying = true;
                        try {
                            uiFit(l, lc, state, text, floor, bw, bh, w, h);
                        } finally {
                            applying = was;
                        }
                    }
                });
                again.setRepeats(false);
                again.start();
            }
        }
    }

    /** The width a label's or button's look and feel asks for (0 when it has no UI). */
    private static int uiWidth(JComponent c) {
        javax.swing.plaf.ComponentUI ui = c instanceof JLabel ? ((JLabel) c).getUI()
                : c instanceof AbstractButton ? ((AbstractButton) c).getUI() : null;
        java.awt.Dimension d = ui == null ? null : ui.getPreferredSize(c);
        return d == null ? 0 : d.width;
    }

    /** Shrinks a label or button in quarter points while its look and feel asks for more width than it has (down to the floor). */
    private static void uiFit(JComponent l, FPMI_LC lc, State state, String text, float floor, double bw, double bh, int w, int h) {
        Font font = l.getFont();
        if (font == null || uiWidth(l) == 0) {
            return;
        }
        float size = font.getSize2D();
        int guard = 0;
        while (size - STEP >= floor && uiWidth(l) > l.getWidth() && guard++ < 40) {
            size -= STEP;
            l.setFont(font.deriveFont(size));
        }
        if (guard == 0) {
            return;
        }
        float f = size - (float) Math.floor(size);
        if (f > 0.48f && f < 0.52f) {
            size -= 0.03f;   // off the half-point, as in shrink()
            l.setFont(font.deriveFont(size));
        }
        lc.setFontRatioX((float) (size / bw));
        lc.setFontRatioY((float) (size / bh));
        boolean stillCut = uiWidth(l) > l.getWidth();
        tooltip(l, state, (size < TINY || stillCut) && Settings.on(Settings.Fix.HOVER) ? text : null);
        state.key = w + "x" + h + "|" + l.getFont().getSize2D() + "|" + text;
        Debug.log("label '%s' ui fit: %.2f after %d steps, cut %s", text, size, guard, stillCut);
    }

    /** The component that holds the text and its padding: a spinner's inner text field, else the component itself. */
    static JComponent host(JComponent c) {
        if (c instanceof JSpinner && ((JSpinner) c).getEditor() instanceof JSpinner.DefaultEditor) {
            return ((JSpinner.DefaultEditor) ((JSpinner) c).getEditor()).getTextField();
        }
        return c;
    }

    /** Back to Vision's own look: its ratios, its border and its rounded font size for the current box. */
    private static void restore(JComponent c, FPMI_LC lc, State state) {
        lc.setFontRatioX(state.ratioX);
        lc.setFontRatioY(state.ratioY);
        if (state.border != null) {
            host(c).setBorder(state.border);
            state.border = null;
        }
        if (state.outer != null) {
            c.setBorder(state.outer);
            state.outer = null;
        }
        if (state.editor != null && c instanceof JSpinner) {
            ((JSpinner) c).getEditor().setBorder(state.editor);
            state.editor = null;
        }
        if (state.margin != null && c instanceof AbstractButton) {
            ((AbstractButton) c).setMargin(state.margin);
            state.margin = null;
        }
        restoreIcon(c, state);
        tooltip(c, state, null);
        // Vision's own font for this size (what FPMILayout.scaleFont computes from the restored ratios): set it here,
        // since a layout pass that doesn't change the component's bounds may not reapply it (popups grown back).
        Rectangle2D b = FPMILayout.getBounds(c);
        if (b != null && b.getWidth() > 0 && b.getHeight() > 0 && c.getFont() != null) {
            int size = Math.max(2, Math.min(Math.round(state.ratioX * (float) b.getWidth()), Math.round(state.ratioY * (float) b.getHeight())));
            if (Math.abs(c.getFont().getSize2D() - size) > 0.01f) {
                c.setFont(c.getFont().deriveFont((float) size));
            }
            if (host(c) != c) {
                host(c).setFont(c.getFont());
            }
        }
        c.revalidate();
    }

    private static void restoreIcon(JComponent c, State state) {
        if (state.iconSaved && c instanceof AbstractButton) {
            AbstractButton b = (AbstractButton) c;
            b.setIcon(state.icon);
            b.setDisabledIcon(state.disabledIcon);
            b.setDisabledSelectedIcon(state.disabledSelectedIcon);
            state.icon = null;
            state.disabledIcon = null;
            state.disabledSelectedIcon = null;
            state.iconSaved = false;
        }
    }

    /** The look and feel's box for a check box or radio button (Synth keeps it in the button's style, not UIManager). */
    private static Icon defaultIcon(AbstractButton b) {
        String key = b instanceof JRadioButton ? "RadioButton.icon" : "CheckBox.icon";
        if (b.getUI() instanceof javax.swing.plaf.synth.SynthUI) {
            javax.swing.plaf.synth.SynthContext context = ((javax.swing.plaf.synth.SynthUI) b.getUI()).getContext(b);
            Icon icon = context.getStyle().getIcon(context, key);
            if (icon != null) {
                return icon;
            }
        }
        return UIManager.getIcon(key);
    }

    /** Shows the text in a large tooltip (or removes ours); a component's own tooltip is never replaced. */
    private static void tooltip(JComponent c, State state, String text) {
        if (text != null && !text.trim().isEmpty()) {
            if (!state.tip && c.getToolTipText() != null) {
                return;
            }
            String html = "<html><div style='font-size:15px; font-weight:bold; padding:2px'>"
                    + text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</div></html>";
            if (!html.equals(c.getToolTipText())) {
                c.setToolTipText(html);
            }
            state.tip = true;
        } else if (state.tip) {
            c.setToolTipText(null);
            state.tip = false;
        }
    }

    /** A border that paints like the look and feel's own but reports smaller insets (more room for the text). */
    static final class ScaledBorder implements Border {
        final Border inner;
        final Insets insets;

        final double scale;

        ScaledBorder(Border inner, Insets insets) {
            this(inner, insets, 1);
        }

        ScaledBorder(Border inner, Insets insets, double scale) {
            this.inner = inner;
            this.insets = insets;
            this.scale = scale;
        }

        @Override
        public void paintBorder(java.awt.Component c, java.awt.Graphics g, int x, int y, int w, int h) {
            // A border that draws thick lines of its own (a momentary button's indicator band and edge line) is drawn
            // smaller with the button, so the text given its room doesn't run under the lines. The look and feel's
            // borders, mostly empty padding, keep their own drawing.
            if (scale < 0.99 && scale > 0.1 && g instanceof java.awt.Graphics2D
                    && drawsLines(inner)) {
                java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
                try {
                    g2.translate(x, y);
                    g2.scale(scale, scale);
                    inner.paintBorder(c, g2, 0, 0, (int) Math.round(w / scale), (int) Math.round(h / scale));
                } finally {
                    g2.dispose();
                }
                return;
            }
            inner.paintBorder(c, g, x, y, w, h);
        }

        @Override
        public Insets getBorderInsets(java.awt.Component c) {
            return (Insets) insets.clone();
        }

        @Override
        public boolean isBorderOpaque() {
            return inner.isBorderOpaque();
        }

        private static boolean drawsLines(Border b) {
            if (b instanceof CompoundBorder) {
                return drawsLines(((CompoundBorder) b).getOutsideBorder()) || drawsLines(((CompoundBorder) b).getInsideBorder());
            }
            return b != null && b.getClass().getName().contains("MomentaryButtonBorder");
        }
    }

    /**
     * How much taller than its room a component's text line was at design size, at Vision's own font for it (1 when
     * it fit; at most 2, about a line's height over its digits' height).
     */
    private static double tolerance(JComponent c, JComponent host, double designHeight) {
        FPMI_LC lc = constraints(c);
        Rectangle2D design = FPMILayout.getPreferredBounds(c);
        State state = states.get(c);
        if (lc == null || design == null || state == null || c.getFont() == null) {
            return 1;
        }
        int size = Math.round(Math.min(state.ratioX * (float) design.getWidth(), state.ratioY * (float) design.getHeight()));
        if (size <= 0) {
            return 1;
        }
        Insets in = host.getInsets();
        double room = c instanceof AbstractButton ? designHeight - 2 : designHeight - in.top - in.bottom;
        if (room <= 0) {
            return 1;
        }
        double t = need(host, c.getFont().deriveFont((float) size)) / room;
        return Math.max(1, Math.min(2, t));
    }

    /** The height a component's text line needs to show whole (see fits). */
    private static double need(JComponent c, Font font) {
        FontMetrics fm = c.getFontMetrics(font);
        // Swing centers the line (ascent + descent) in the room, and digits and capitals only fill the middle of it:
        // the tops of the digits stay inside while room >= 2 x digit height - ascent + descent, and the baseline
        // while room >= ascent - descent. Requiring the whole line to fit shrank text that Vision draws whole.
        int asc = fm.getAscent();
        int desc = fm.getDescent();
        if (c instanceof JTextField) {
            // In a running client a value box doesn't place its line where the centered rule expects (tested at
            // 125 % display scaling: a pixel cut off the tops or bottoms of the digits even with two pixels spare),
            // so there the whole line must fit, with one pixel of slack.
            return asc + desc;
        }
        double digit = font.createGlyphVector(fm.getFontRenderContext(), "0").getVisualBounds().getHeight();
        return Math.max(asc - desc, 2 * digit - asc + desc);
    }

    private static boolean fits(JComponent c, Font font, String text, int room, int widthRoom) {
        double need = need(c, font);
        if (need > room + 1) {
            return false;
        }
        // One pixel to spare: Swing measures the text again with rounding and ends it in "..." when it doesn't fit.
        if (text == null || text.isEmpty()) {
            return true;
        }
        if (textWidth(c, font, text) > widthRoom - 1) {
            return false;
        }
        return !swingCuts(c, font, text);
    }

    /**
     * Whether Swing's own label layout (SwingUtilities.layoutCompoundLabel) would end a label's or button's plain text
     * in "..." at this font, measured with the component's font metrics and with those of its screen graphics (which
     * carry the display scaling). A label's look and feel can still ask for more: fit() checks its UI once the font
     * is set.
     */
    static boolean swingCuts(JComponent c, Font font, String text) {
        if (!(c instanceof JLabel || c instanceof AbstractButton) || text == null || text.isEmpty()
                || text.regionMatches(true, 0, "<html", 0, 5) || c.getWidth() <= 0 || c.getHeight() <= 0) {
            return false;
        }
        Insets in = c.getInsets();
        java.awt.Rectangle view = new java.awt.Rectangle(in.left, in.top, c.getWidth() - in.left - in.right,
                c.getHeight() - in.top - in.bottom);
        List<FontMetrics> metrics = new ArrayList<>();
        metrics.add(c.getFontMetrics(font));
        java.awt.Graphics g = null;
        try {
            g = c.getGraphics();
            if (g != null) {
                metrics.add(g.getFontMetrics(font));
            }
        } catch (RuntimeException ignored) {
            // no screen graphics: the component's own metrics are enough
        } finally {
            if (g != null) {
                g.dispose();
            }
        }
        for (FontMetrics fm : metrics) {
            String shown;
            if (c instanceof JLabel) {
                JLabel l = (JLabel) c;
                shown = SwingUtilities.layoutCompoundLabel(l, fm, text, l.getIcon(), l.getVerticalAlignment(),
                        l.getHorizontalAlignment(), l.getVerticalTextPosition(), l.getHorizontalTextPosition(),
                        new java.awt.Rectangle(view), new java.awt.Rectangle(), new java.awt.Rectangle(), l.getIconTextGap());
            } else {
                AbstractButton b = (AbstractButton) c;
                shown = SwingUtilities.layoutCompoundLabel(b, fm, text, b.getIcon(), b.getVerticalAlignment(),
                        b.getHorizontalAlignment(), b.getVerticalTextPosition(), b.getHorizontalTextPosition(),
                        new java.awt.Rectangle(view), new java.awt.Rectangle(), new java.awt.Rectangle(),
                        b.getIcon() == null ? 0 : b.getIconTextGap());
            }
            if (!text.equals(shown)) {
                return true;
            }
        }
        return false;
    }

    private static final java.awt.font.FontRenderContext FRC_AA_FRACTIONAL = new java.awt.font.FontRenderContext(null, true, true);
    private static final java.awt.font.FontRenderContext FRC_AA = new java.awt.font.FontRenderContext(null, true, false);

    /**
     * The text's width the way it may be drawn: whole-pixel advances (the component's metrics), and antialiased with
     * fractional metrics, as Vision paints. At a few points the fractional width runs a pixel wider ("MGD" at 4.5 pt:
     * 10 px measured, 11.1 px drawn in an 11 px label, which Swing then cut to "M...").
     */
    static double textWidth(JComponent c, Font font, String text) {
        double w = c.getFontMetrics(font).stringWidth(text);
        w = Math.max(w, Math.ceil(font.getStringBounds(text, FRC_AA_FRACTIONAL).getWidth()));
        w = Math.max(w, Math.ceil(font.getStringBounds(text, FRC_AA).getWidth()));
        // At the display's scaling (125 %, or a phone's over Remote Desktop) glyphs are hinted to whole device pixels,
        // and a Remote Desktop session usually turns font smoothing off: small text then runs a few pixels wider than
        // the unscaled measure (labels and title-bar tabs ended in "..." only there).
        java.awt.GraphicsConfiguration gc = c.getGraphicsConfiguration();
        java.awt.geom.AffineTransform tx = gc == null ? null : gc.getDefaultTransform();
        if (tx != null && !tx.isIdentity()) {
            for (boolean aa : new boolean[] {true, false}) {
                java.awt.font.FontRenderContext frc = new java.awt.font.FontRenderContext(tx, aa, false);
                w = Math.max(w, Math.ceil(font.getStringBounds(text, frc).getWidth()));
            }
        }
        return w;
    }

    private static String text(JComponent c) {
        if (c instanceof JTextField) {
            return ((JTextField) c).getText();
        }
        if (c instanceof JSpinner) {
            JComponent host = host(c);
            return host instanceof JTextField ? ((JTextField) host).getText() : "";
        }
        if (c instanceof JLabel) {
            return ((JLabel) c).getText();
        }
        return ((AbstractButton) c).getText();
    }

    private static int iconWidth(JComponent c) {
        Icon icon = null;
        int gap = 0;
        if (c instanceof JLabel) {
            icon = ((JLabel) c).getIcon();
            gap = ((JLabel) c).getIconTextGap();
        } else if (c instanceof AbstractButton) {
            icon = ((AbstractButton) c).getIcon();
            gap = ((AbstractButton) c).getIconTextGap();
        }
        if (icon == null && (c instanceof JCheckBox || c instanceof JRadioButton)) {
            icon = defaultIcon((AbstractButton) c);
        }
        if (icon == null) {
            return 0;
        }
        int iw = icon.getIconWidth();
        if (icon instanceof javax.swing.plaf.synth.SynthIcon && c.getUI() instanceof javax.swing.plaf.synth.SynthUI) {
            iw = ((javax.swing.plaf.synth.SynthIcon) icon).getIconWidth(((javax.swing.plaf.synth.SynthUI) c.getUI()).getContext(c));
        }
        return iw + gap;
    }

    /** Gives a component Vision's own font and border back and forgets it (its fix was turned off). */
    static void release(JComponent c) {
        State state = states.remove(c);
        if (state == null) {
            return;
        }
        c.removePropertyChangeListener("font", WATCHER);
        c.removePropertyChangeListener("text", WATCHER);
        c.removePropertyChangeListener("value", WATCHER);
        FPMI_LC lc = FPMILayout.getLayoutConstraints(c);
        applying = true;
        try {
            if (lc != null) {
                restore(c, lc, state);
            } else {
                if (state.border != null) {
                    host(c).setBorder(state.border);
                }
                restoreIcon(c, state);
            }
        } finally {
            applying = false;
        }
    }

    /** A setting changed: apply every fix again, in every client window. */
    static void refresh() {
        if (listener == null) {
            return;
        }
        try {
            LafText.apply(Settings.on(Settings.Fix.ENABLED));
        } catch (Throwable t) {
            LOG.debug("Could not set the look and feel's text scaling", t);
        }
        MinimumSize.scanAll();
        for (Frame f : Frame.getFrames()) {
            ClientScale.walk(f, c -> {
                State st = states.get(c);
                if (st != null) {
                    st.key = null;
                }
                if (c instanceof JTextField || c instanceof JSpinner || c instanceof JLabel || c instanceof AbstractButton || c instanceof TemplateHolder
                        || InnerParts.handles(c)) {
                    queue(c);
                }
            });
        }
    }

    private static void restoreAll() {
        applying = true;
        try {
            for (Map.Entry<JComponent, State> e : new ArrayList<>(states.entrySet())) {
                JComponent c = e.getKey();
                c.removePropertyChangeListener("font", WATCHER);
                c.removePropertyChangeListener("text", WATCHER);
                c.removePropertyChangeListener("value", WATCHER);
                FPMI_LC lc = FPMILayout.getLayoutConstraints(c);
                if (lc != null) {
                    restore(c, lc, e.getValue());
                }
                c.revalidate();
            }
            states.clear();
            for (Map.Entry<JComponent, Border> e : new ArrayList<>(holderFrames.entrySet())) {
                e.getKey().setBorder(e.getValue());
            }
            holderFrames.clear();
            MinimumSize.restoreAll();
            ClientScale.restoreAll();
            InnerParts.restoreAll();
            try {
                LafText.apply(false);
            } catch (Throwable t) {
                LOG.debug("Could not give the look and feel's text scaling back", t);
            }
        } finally {
            applying = false;
        }
    }
}
