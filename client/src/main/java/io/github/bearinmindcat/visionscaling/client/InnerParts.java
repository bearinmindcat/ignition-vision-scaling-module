package io.github.bearinmindcat.visionscaling.client;

import com.inductiveautomation.factorypmi.application.VisionDesktop;
import com.inductiveautomation.factorypmi.application.components.AlarmStatusTable;
import com.inductiveautomation.factorypmi.application.components.PMICommentsPanel2;
import com.inductiveautomation.factorypmi.application.components.PMIDateRange;
import com.inductiveautomation.factorypmi.application.components.PMIDateTimePopupSelector;
import com.inductiveautomation.factorypmi.application.components.PMIEasyChart;
import com.inductiveautomation.factorypmi.application.components.PMIMeter;
import com.inductiveautomation.factorypmi.application.components.PMINStateButton;
import com.inductiveautomation.factorypmi.application.components.PMITable;
import com.inductiveautomation.factorypmi.application.components.VisionAdvancedTable;
import com.inductiveautomation.factorypmi.application.components.tabstrip.PMITabStrip;
import com.inductiveautomation.factorypmi.application.components.tabstrip.TabHolderPanel;
import com.inductiveautomation.factorypmi.application.components.util.FPMILayout;
import com.inductiveautomation.factorypmi.application.components.util.FPMI_LC;
import com.inductiveautomation.ignition.common.BasicDataset;
import com.inductiveautomation.ignition.common.Dataset;
import java.awt.Font;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shrinks the parts Vision's layout doesn't: a tab strip's tabs (their fonts live in its tab data, plus text padding
 * and space between tabs) and an alarm status table's rows, header and Acknowledge/Shelve buttons. Each is scaled by
 * how much smaller than its design size the component is drawn, and put back at (nearly) design size.
 */
final class InnerParts {

    private static final Logger LOG = LoggerFactory.getLogger("VisionScalingFix");
    private static final String[] FONT_COLUMNS = {"SELECTED_FONT", "UNSELECTED_FONT"};
    /** Where Vision keeps a component's design size (FPMILayout._getPrefSize reads it). */
    private static final String PREF_SIZE = "vision.prefsize2d";
    /** Pixels a shortened side strip keeps under its last tab (Vision shows arrows once the tabs reach its height). */
    private static final int HUG_SPARE = 3;
    /** Set while everything is put back (module removed): side strips take the restore path too. */
    private static boolean restoring;
    /** A tab without a font of its own uses this (TabAttribute's default, "font(Dialog,PLAIN,12)"). */
    private static final Font DEFAULT_TAB_FONT = new Font("Dialog", Font.PLAIN, 12);
    /** Vision's text form of a font, as tab data may hold it: font(Dialog,bold,11). */
    private static final java.util.regex.Pattern FONT_TEXT =
            java.util.regex.Pattern.compile("(?i)font\\(([^,]+),([^,]+),\\s*(\\d+)\\s*\\)");

    /** A tab's font: a Font, or its text form (the field project's tabs hold "font(Dialog,bold,11)"); else Vision's default. */
    static Font tabFont(Object v) {
        if (v instanceof Font) {
            return (Font) v;
        }
        if (v instanceof String) {
            java.util.regex.Matcher m = FONT_TEXT.matcher(((String) v).trim());
            if (m.matches()) {
                String style = m.group(2).trim().toLowerCase();
                int st = (style.contains("bold") ? Font.BOLD : 0) | (style.contains("italic") ? Font.ITALIC : 0);
                try {
                    return new Font(m.group(1).trim(), st, Integer.parseInt(m.group(3).trim()));
                } catch (NumberFormatException ignored) {
                    // not a size: Vision's default below
                }
            }
        }
        return DEFAULT_TAB_FONT;
    }

    /** What a side tab's renderer keeps beside its label (pixels, both sides together). */
    private static final int SIDE_TAB_MARGIN = 14;

    private static final Map<PMITabStrip, TabState> tabs = new WeakHashMap<>();
    private static final Map<AlarmStatusTable, TableState> tables = new WeakHashMap<>();
    private static final Map<JComponent, GridState> grids = new WeakHashMap<>();
    private static final Map<PMIEasyChart, ChartState> charts = new WeakHashMap<>();
    private static final Map<PMICommentsPanel2, NotesState> notes = new WeakHashMap<>();
    /**
     * A Multi-State Button: a panel of plain buttons. Vision scales the panel's font and passes it on, but the
     * buttons keep the look and feel's fixed padding, so short labels ("XTRACE") end in "..." in a small client.
     * Per button: its own border while a scaled one replaces it.
     */
    private static final Map<PMINStateButton, Map<AbstractButton, javax.swing.border.Border>> nstates = new WeakHashMap<>();

    /**
     * A Comments Panel (an operator log). Vision scales its font and the panel passes it on to the notes, but its
     * Add Note bar keeps its own font and icon, and the padding between notes is fixed pixels.
     */
    private static final class NotesState {
        final int padding;
        final Map<JComponent, Font> fonts = new WeakHashMap<>();
        final Map<javax.swing.JLabel, javax.swing.Icon> icons = new WeakHashMap<>();
        double scale = 1;

        NotesState(int padding) {
            this.padding = padding;
        }
    }

    /** A Table or Power Table: row height and header font (Vision's layout scales neither). */
    private static final class GridState {
        final int rowHeight;
        final Font headerFont;
        double scale = 1;

        GridState(int rowHeight, Font headerFont) {
            this.rowHeight = rowHeight;
            this.headerFont = headerFont;
        }
    }

    /**
     * An Easy Chart: the fonts of its title and axes (the live JFreeChart objects, keyed by object, so axes that
     * Vision builds anew are picked up), and the pen panel's check boxes and labels.
     */
    private static final class ChartState {
        final Map<Object, Font[]> parts = new WeakHashMap<>();
        double scale = 1;
        // The date range strip under the plot (zoom bar, slider, Apply): its height comes from its contents, so at a
        // small size it kept its full height and squeezed the plot out. It shrinks with the chart.
        PMIDateRange range;
        java.awt.Dimension rangePref;
        boolean rangePrefSet;
        java.awt.Dimension rangeMin;
        boolean rangeMinSet;
        // Its slider (the long track under the zoom bar) keeps a fixed preferred height: scaled with the chart.
        JComponent slider;
        java.awt.Dimension sliderPref;
        boolean sliderPrefSet;
        java.awt.Dimension sliderMin;
        boolean sliderMinSet;
        int height;              // the chart height the date range was last sized for
        // A realtime chart's controls ("Last n units", the pause button): their own preferred size (null if not
        // set), their natural size, and a button's icon.
        final Map<JComponent, Object[]> realtime = new WeakHashMap<>();
        // The "Last n" spinner: its text follows the chart's font, but its frame (8 px in Ignition's look and feel)
        // and arrow buttons keep their pixel size, so a shrunk spinner had no room left for the number.
        final Map<javax.swing.JSpinner, SpinnerParts> spinners = new WeakHashMap<>();
        // The units list's arrow button: its own preferred size (or null) and its natural one.
        final Map<AbstractButton, java.awt.Dimension[]> comboArrows = new WeakHashMap<>();
    }
    private static boolean busy;

    private static final class TabState {
        final Dataset original;
        final int padding;
        final int space;
        final Font font;          // the strip's own font: tabs without a font of their own use it
        final Float ratioX;       // and Vision's ratios for it, when Vision scales it
        final Float ratioY;
        Dataset applied;          // the tab data as the strip holds it after we set it (Vision copies it)
        double scale = 1;
        int width = -1;           // the strip width the labels were fitted to
        int height = -1;          // and its height (side tabs are fitted to it)
        final java.awt.geom.Point2D design;  // the strip's design size (Vision's vision.prefsize2d), while hug() shortens it

        TabState(PMITabStrip t) {
            Object p = t.getClientProperty(PREF_SIZE);
            design = p instanceof java.awt.geom.Point2D ? (java.awt.geom.Point2D) ((java.awt.geom.Point2D) p).clone() : null;
            original = t.getTabData();
            padding = t.getTextPadding();
            space = t.getInterTabSpace();
            font = t.getFont();
            FPMI_LC lc = FitText.constraints(t);
            ratioX = lc == null ? null : lc.getFontRatioX();
            ratioY = lc == null ? null : lc.getFontRatioY();
        }
    }

    private static final class TableState {
        final int rowHeight;
        final Font headerFont;
        final Map<AbstractButton, Font> buttons = new HashMap<>();
        double scale = 1;

        TableState(AlarmStatusTable t) {
            rowHeight = t.getRowHeight();
            headerFont = t.getTableHeaderFont();
        }
    }

    private InnerParts() {
    }

    static boolean handles(JComponent c) {
        return c instanceof PMITabStrip || c instanceof AlarmStatusTable || c instanceof PMITable
                || c instanceof VisionAdvancedTable || c instanceof PMIEasyChart || c instanceof PMICommentsPanel2
                || c instanceof PMINStateButton || c instanceof PMIMeter || c instanceof PMIDateTimePopupSelector;
    }

    /** How much smaller than its design size the component is drawn (at most 1). */
    static double scaleOf(JComponent c) {
        Rectangle2D design = FPMILayout.getPreferredBounds(c);
        Rectangle2D now = FPMILayout.getBounds(c);
        if (design == null || now == null || design.getWidth() <= 0 || design.getHeight() <= 0) {
            return 1;
        }
        return Math.min(1, Math.min(now.getWidth() / design.getWidth(), now.getHeight() / design.getHeight()));
    }

    static void fit(JComponent c) {
        if (busy) {
            return;
        }
        busy = true;
        try {
            // Like docked windows: only while the client is smaller than full screen, so a maximized client keeps
            // Vision's own look (screens designed larger than the screen are drawn shrunk even then). With "Screens
            // bigger than the monitor", also inside a docked window squeezed at full screen (a side menu built
            // taller than the client: its tabs have to fit).
            VisionDesktop desktop = (VisionDesktop) SwingUtilities.getAncestorOfClass(VisionDesktop.class, c);
            boolean small = desktop != null && (ClientScale.scaleOf(desktop) < ClientScale.FULL
                    || ClientScale.inSqueezedDock(c, desktop));
            double s = small && Settings.on(Settings.Fix.PARTS) ? scaleOf(c) : 1;
            if (s >= FitText.SHRUNK) {
                s = 1;
            }
            if (c instanceof PMITabStrip) {
                tab((PMITabStrip) c, s);
            } else if (c instanceof AlarmStatusTable) {
                table((AlarmStatusTable) c, s);
                if (Settings.on(Settings.Fix.PARTS)) {
                    AlarmStatusTable a = (AlarmStatusTable) c;
                    // The saved view may be applied again once the table has its alarms: after a new width, share
                    // the columns out again shortly after too.
                    for (int delay : columns(a, false) ? new int[] {600, 2500} : new int[0]) {
                        javax.swing.Timer again = new javax.swing.Timer(delay, e -> {
                            if (a.isShowing()) {
                                try {
                                    columns(a, true);
                                } catch (RuntimeException ex) {
                                    LOG.debug("Could not share out alarm table columns", ex);
                                }
                            }
                        });
                        again.setRepeats(false);
                        again.start();
                    }
                }
            } else if (c instanceof PMIEasyChart) {
                chart((PMIEasyChart) c, s);
            } else if (c instanceof PMICommentsPanel2) {
                notes((PMICommentsPanel2) c, s);
            } else if (c instanceof PMINStateButton) {
                nstate((PMINStateButton) c, s);
            } else if (c instanceof PMIMeter) {
                meter((PMIMeter) c, s);
            } else if (c instanceof PMIDateTimePopupSelector) {
                dateBox((PMIDateTimePopupSelector) c, s);
            } else {
                grid(c, s);
            }
        } catch (Throwable t) {
            LOG.debug("Could not scale {}", c.getName(), t);
        } finally {
            busy = false;
        }
    }

    private static void tab(PMITabStrip t, double s) {
        TabState st = tabs.get(t);
        if (st != null && st.applied != null && t.getTabData() != st.applied) {
            unhug(t, st);
            tabs.remove(t);  // The project changed the tabs: start again from those.
            st = null;
        }
        boolean side = t.getOrientation() == PMITabStrip.ORIENTATION_LEFT || t.getOrientation() == PMITabStrip.ORIENTATION_RIGHT;
        if (s == 1) {
            if (side && Settings.on(Settings.Fix.PARTS) && !restoring) {
                // Side tabs that don't fit their strip at full size: Vision covers the last ones with scroll arrows
                // (a menu of 12 tabs 66 px tall in an 815 px strip; built in Ignition 7.9, whose font was a little
                // shorter). The padding gives way so every tab shows; the fonts stay.
                if (st == null) {
                    st = new TabState(t);
                    if (st.original == null) {
                        return;
                    }
                    tabs.put(t, st);
                }
                if (st.scale != 1) {
                    setTabData(t, st.original);
                    st.scale = 1;
                }
                st.width = t.getWidth();
                st.height = t.getHeight();
                if (t.getInterTabSpace() != st.space) {
                    t.setInterTabSpace(st.space);
                }
                int room = fullHeight(t, st);
                int pad = settle(t, sidePadding(t, st, st.original, st.padding, st.space), st.padding, room);
                if (pad < st.padding) {
                    st.applied = t.getTabData();
                    hug(t, st, room);
                    return;
                }
            }
            if (st != null) {
                tabs.remove(t);
                // Only what was changed goes back: a menu that fits at its own size was never changed.
                if (st.scale != 1) {
                    setTabData(t, st.original);
                }
                if (t.getTextPadding() != st.padding) {
                    t.setTextPadding(st.padding);
                }
                if (t.getInterTabSpace() != st.space) {
                    t.setInterTabSpace(st.space);
                }
                unhug(t, st);
            }
            return;
        }
        if (st == null) {
            st = new TabState(t);
            if (st.original == null) {
                return;
            }
            tabs.put(t, st);
        }
        if (Math.abs(st.scale - s) < 0.01 && st.width == t.getWidth() && st.height == t.getHeight()) {
            return;   // same scale and size: nothing to refit (a narrower strip needs smaller labels)
        }
        st.width = t.getWidth();
        st.height = t.getHeight();
        double fontScale = s;
        if (t.getOrientation() == PMITabStrip.ORIENTATION_LEFT || t.getOrientation() == PMITabStrip.ORIENTATION_RIGHT) {
            // A side strip is as wide as its window: shrink the labels further until the widest one fits. Text
            // padding makes side tabs taller, not narrower (a strip with padding 50 still fits a label across almost
            // its whole width), so the room is the width less the renderer's few pixels. A label that didn't fit at
            // design size either (Vision cuts it) only shrinks as much as the strip got narrower.
            double room = t.getWidth() - SIDE_TAB_MARGIN;
            double widest = widestLabel(t, st, s);
            if (widest > 0 && room > 0 && widest > room) {
                Rectangle2D design = FPMILayout.getPreferredBounds(t);
                double designRoom = design == null ? 0 : design.getWidth() - SIDE_TAB_MARGIN;
                double atDesign = widest / s;
                double was = designRoom > 0 && atDesign > designRoom ? designRoom / atDesign : 1;
                fontScale = s * Math.min(1, (room / widest) / was);
            }
            Debug.log("tabstrip %dx%d scale %.3f room %.1f widest %.1f fontScale %.3f", t.getWidth(), t.getHeight(), s, room, widest, fontScale);
        }
        BasicDataset scaled = new BasicDataset(st.original);
        for (String name : FONT_COLUMNS) {
            int col = scaled.getColumnNames().indexOf(name);
            if (col < 0) {
                continue;
            }
            for (int row = 0; row < scaled.getRowCount(); row++) {
                Object v = scaled.getValueAt(row, col);
                Font f = tabFont(v);
                scaled.setValueAt(row, col, f.deriveFont(Math.max(4f, (float) (f.getSize2D() * fontScale))));
            }
        }
        st.scale = s;
        setTabData(t, scaled);
        st.applied = t.getTabData();
        int pad = Math.max(2, (int) Math.round(st.padding * s));
        int space = Math.max(0, (int) Math.round(st.space * s));
        t.setInterTabSpace(space);
        if (t.getOrientation() == PMITabStrip.ORIENTATION_LEFT || t.getOrientation() == PMITabStrip.ORIENTATION_RIGHT) {
            int room = fullHeight(t, st);
            settle(t, sidePadding(t, st, scaled, pad, space), pad, room);
            hug(t, st, room);
        } else {
            t.setTextPadding(pad);
        }
    }

    /**
     * Gives a tab strip new tab data without navigating. Vision's setTabData clears the selected tab and selects it
     * again, and a strip in "swap to window" mode swaps the main screen to the selected tab's window whenever its
     * selection is set (NavUtilities.swapTo, which does nothing only when that window is already the main screen). So
     * every time the tabs were refitted, each side menu put its own last tab back: the client started on the screen
     * a menu was saved with instead of the project's startup window, and a screen opened by a button (a trend) closed
     * again at once. Navigation is off while the data is set; the selection itself stays as it was.
     */
    private static void setTabData(PMITabStrip t, Dataset data) {
        int nav = t.getNavigationMode();
        if (nav != PMITabStrip.NAVMODE_DISABLED) {
            t.setNavigationMode(PMITabStrip.NAVMODE_DISABLED);
        }
        try {
            t.setTabData(data);
        } finally {
            if (nav != PMITabStrip.NAVMODE_DISABLED) {
                t.setNavigationMode(nav);
            }
        }
    }

    /**
     * Sets a side strip's text padding to the most, up to max, at which Vision lays its tabs out without scroll arrows,
     * starting from the estimate: Vision's own layout decides (its tab holder asking less height than the strip has),
     * so whole-pixel rounding in the estimate neither brings the arrows back nor leaves padding unused.
     */
    private static int settle(PMITabStrip t, int pad, int max, int room) {
        pad = Math.max(2, Math.min(pad, max));
        if (t.getTextPadding() != pad) {
            t.setTextPadding(pad);
        }
        Boolean covered = arrows(t, room);
        if (covered == null) {
            return pad;
        }
        while (covered && pad > 2) {
            pad--;
            t.setTextPadding(pad);
            covered = arrows(t, room);
        }
        while (!covered && pad < max) {
            t.setTextPadding(pad + 1);
            if (Boolean.TRUE.equals(arrows(t, room))) {
                t.setTextPadding(pad);
                break;
            }
            pad++;
        }
        return pad;
    }

    /**
     * Whether Vision covers a side strip's last tabs with scroll arrows at its current settings: its tab holder asks at
     * least the strip's inner height (VerticalTabStripLayoutManager). Null when the strip has no tab holder.
     */
    private static Boolean arrows(PMITabStrip t, int room) {
        TabHolderPanel holder = holder(t);
        if (holder == null) {
            return null;
        }
        holder.invalidate();
        java.awt.Insets in = t.getInsets();
        return holder.getPreferredSize().height >= room - in.top - in.bottom;
    }

    private static TabHolderPanel holder(PMITabStrip t) {
        for (java.awt.Component k : t.getComponents()) {
            if (k instanceof TabHolderPanel) {
                return (TabHolderPanel) k;
            }
        }
        return null;
    }

    /** The strip's height at its own design size (hug() may have shortened it): its height now scaled back up. */
    private static int fullHeight(PMITabStrip t, TabState st) {
        Object now = t.getClientProperty(PREF_SIZE);
        if (st.design == null || !(now instanceof java.awt.geom.Point2D) || ((java.awt.geom.Point2D) now).getY() <= 0) {
            return t.getHeight();
        }
        return (int) Math.floor(t.getHeight() * st.design.getY() / ((java.awt.geom.Point2D) now).getY());
    }

    /**
     * Ends a side strip a few pixels under its last tab, as the menu was drawn at design size. Tabs are whole pixels
     * tall, so once the padding has gone as far as it can, up to a pixel per tab is left over (26 px under a menu of
     * 33 tabs): Vision would draw it as an empty band of tab background, where the design shows the window below.
     * The strip's design height (vision.prefsize2d) is set to what the tabs need, so Vision lays it out that tall.
     */
    private static void hug(PMITabStrip t, TabState st, int room) {
        TabHolderPanel holder = holder(t);
        Object now = t.getClientProperty(PREF_SIZE);
        if (holder == null || st.design == null || !(now instanceof java.awt.geom.Point2D) || t.getHeight() <= 0) {
            return;
        }
        double cur = ((java.awt.geom.Point2D) now).getY();
        java.awt.Insets in = t.getInsets();
        holder.invalidate();
        int need = holder.getPreferredSize().height + in.top + in.bottom + HUG_SPARE;
        if (need < room && room - need > holder.getComponentCount()) {
            // More than a pixel per tab to spare: the menu was built with empty space under its tabs (a few tabs in a
            // tall strip), not filled by them. It keeps that space, as designed.
            unhug(t, st);
            return;
        }
        double target = need >= room ? st.design.getY() : Math.min(st.design.getY(), Math.ceil(need * cur / t.getHeight() * 100) / 100);
        // A pixel either way is left alone while no arrows show: whole-pixel layout otherwise flipped a strip between
        // two heights on successive passes.
        if (Math.abs(target - cur) * t.getHeight() / cur < 2 && !Boolean.TRUE.equals(arrows(t, t.getHeight()))) {
            return;
        }
        if (Math.abs(target - cur) > 0.25) {
            Debug.log("side strip %s: %d px of %d used, design height %.1f -> %.1f", t.getName(), need, room, cur, target);
            t.putClientProperty(PREF_SIZE, new java.awt.geom.Point2D.Double(st.design.getX(), target));
            t.invalidate();
            if (t.getParent() != null) {
                t.getParent().revalidate();
            }
        }
    }

    /** Gives a side strip its own design height back. */
    private static void unhug(PMITabStrip t, TabState st) {
        Object now = t.getClientProperty(PREF_SIZE);
        if (st.design != null && now instanceof java.awt.geom.Point2D
                && Math.abs(((java.awt.geom.Point2D) now).getY() - st.design.getY()) > 0.01) {
            t.putClientProperty(PREF_SIZE, st.design.clone());
            t.invalidate();
            if (t.getParent() != null) {
                t.getParent().revalidate();
            }
        }
    }

    /**
     * Side tabs fit their strip: a tab is its text height plus the padding (VerticalTabStripLayoutManager), and when
     * the tabs come to the strip's height Vision covers its bottom with scroll arrows. The padding gives way (to 2 px)
     * until every tab fits, whether the strip shrank (whole-pixel text heights and rounded padding left four tabs a
     * few pixels short) or the menu was built too tall for its strip.
     */
    private static int sidePadding(PMITabStrip t, TabState st, Dataset scaled, int pad, int space) {
        int n = 0;
        int widest = 0;  // the tallest tab's text (size mode 0: every tab gets it)
        int sum = 0;     // all tabs' own text heights (size mode 1)
        int hidden = scaled.getColumnNames().indexOf("HIDDEN");
        // Measured as Vision does (TabComponent.getStringHeight): the line's string bounds height at the tab's selected
        // and unselected fonts, with the strip's graphics, cut to whole pixels. FontMetrics.getHeight() rounds the
        // ascent and descent up and came out 1 to 2 px taller per tab, so a menu of 31 tabs got ~50 px less padding than
        // it needed and an empty band under its last tab.
        java.awt.Graphics g = t.getGraphics();
        try {
            for (int row = 0; row < scaled.getRowCount(); row++) {
                if (hidden >= 0 && Boolean.TRUE.equals(scaled.getValueAt(row, hidden))) {
                    continue;
                }
                n++;
                double h = 0;
                for (String name : FONT_COLUMNS) {
                    int col = scaled.getColumnNames().indexOf(name);
                    if (col < 0) {
                        continue;
                    }
                    Font f = tabFont(scaled.getValueAt(row, col));
                    java.awt.FontMetrics fm = t.getFontMetrics(f);
                    h = Math.max(h, g != null ? fm.getStringBounds("X", g).getHeight()
                            : f.getStringBounds("X", fm.getFontRenderContext()).getHeight());
                }
                widest = Math.max(widest, (int) h);
                sum += (int) h;
            }
        } finally {
            if (g != null) {
                g.dispose();
            }
        }
        if (n == 0 || t.getHeight() <= 0) {
            return pad;
        }
        int text = t.getSizeMode() == 1 ? sum : n * widest;
        while (pad > 2 && 5 + space * (n - 1) + text + n * pad >= t.getHeight()) {
            pad--;
        }
        Debug.log("side tabs %d: text %d pad %d of %d, strip %d", n, text, pad, st.padding, t.getHeight());
        return pad;
    }

    /** The widest tab label at the scaled fonts (a tab's own font, else the strip's), in pixels. */
    private static double widestLabel(PMITabStrip t, TabState st, double s) {
        Dataset data = st.original;
        int nameCol = data.getColumnNames().indexOf("DISPLAY_NAME");
        if (nameCol < 0) {
            nameCol = data.getColumnNames().indexOf("NAME");
        }
        if (nameCol < 0) {
            return 0;
        }
        double widest = 0;
        for (int row = 0; row < data.getRowCount(); row++) {
            Object label = data.getValueAt(row, nameCol);
            if (label == null) {
                continue;
            }
            for (String fontCol : FONT_COLUMNS) {
                int col = data.getColumnNames().indexOf(fontCol);
                Object f = col < 0 ? null : data.getValueAt(row, col);
                Font base = tabFont(f);
                {
                    Font scaledFont = base.deriveFont((float) (base.getSize2D() * s));
                    widest = Math.max(widest, t.getFontMetrics(scaledFont).stringWidth(label.toString()));
                }
            }
        }
        return widest;
    }

    private static void table(AlarmStatusTable t, double s) {
        TableState st = tables.get(t);
        if (s == 1) {
            if (st != null) {
                tables.remove(t);
                t.setRowHeight(st.rowHeight);
                if (st.headerFont != null) {
                    t.setTableHeaderFont(st.headerFont);
                }
                st.buttons.forEach(AbstractButton::setFont);
                t.revalidate();
            }
            return;
        }
        if (st == null) {
            st = new TableState(t);
            tables.put(t, st);
        }
        if (Math.abs(st.scale - s) < 0.01) {
            return;
        }
        st.scale = s;
        t.setRowHeight(Math.max(6, (int) Math.round(st.rowHeight * s)));
        if (st.headerFont != null) {
            t.setTableHeaderFont(st.headerFont.deriveFont(Math.max(4f, (float) (st.headerFont.getSize2D() * s))));
        }
        TableState state = st;
        double factor = s;
        ClientScale.walk(t, c -> {
            if (c instanceof AbstractButton && FitText.constraints(c) == null && c.getFont() != null) {
                Font original = state.buttons.computeIfAbsent((AbstractButton) c, b -> b.getFont());
                c.setFont(original.deriveFont(Math.max(4f, (float) (original.getSize2D() * factor))));
            }
        });
        t.revalidate();
    }

    /** Alarm table -> the width its columns were last shared out for. */
    private static final Map<javax.swing.JTable, Integer> columnRoom = new WeakHashMap<>();

    /**
     * Alarm table columns keep the shares of the width they were saved with. The saved view (Default View) gives a
     * column a preferred width (often the 15 px minimum) and the width it had; Swing splits a table's spare width
     * evenly over its columns, so at design size a 15 px "Active Time" column is 121 px wide, and in a table drawn
     * smaller the spare width goes and that column with it ("Acti..." and "12...." for the date). Each column gets
     * its saved width's share of the room instead (the same widths at design size).
     */
    private static boolean columns(AlarmStatusTable t, boolean force) {
        Map<String, Integer> saved = savedWidths(t.getDefaultView());
        javax.swing.JTable table = innerTable(t);
        if (saved.isEmpty() || table == null) {
            return false;
        }
        int room = table.getParent() instanceof javax.swing.JViewport ? table.getParent().getWidth() : table.getWidth();
        if (room <= 0) {
            return false;
        }
        Integer last = columnRoom.get(table);
        if (!force && last != null && last == room) {
            return false;   // already shared out for this width (an operator may have dragged a column since)
        }
        javax.swing.table.TableColumnModel cm = table.getColumnModel();
        java.util.List<javax.swing.table.TableColumn> mine = new ArrayList<>();
        double total = 0;
        int other = 0;
        for (int i = 0; i < cm.getColumnCount(); i++) {
            javax.swing.table.TableColumn col = cm.getColumn(i);
            Integer w = saved.get(String.valueOf(col.getHeaderValue()));
            if (w != null && w > 0) {
                mine.add(col);
                total += w;
            } else {
                other += col.getWidth();
            }
        }
        int left = room - other;
        if (mine.isEmpty() || total <= 0 || left <= 0) {
            return false;
        }
        int given = 0;
        for (int i = 0; i < mine.size(); i++) {
            javax.swing.table.TableColumn col = mine.get(i);
            int w = i == mine.size() - 1 ? left - given
                    : (int) Math.round(saved.get(String.valueOf(col.getHeaderValue())) * left / total);
            w = Math.max(col.getMinWidth(), w);
            given += w;
            col.setPreferredWidth(w);
            col.setWidth(w);
        }
        columnRoom.put(table, room);
        table.revalidate();
        table.repaint();
        if (table.getTableHeader() != null) {
            table.getTableHeader().repaint();
        }
        Debug.log("alarm table columns: %d shared over %d px", mine.size(), left);
        return true;
    }

    /** Column name -> width from a saved alarm table view ("version, table width, then name, index, max, min, preferred, width" per column). */
    static Map<String, Integer> savedWidths(String view) {
        Map<String, Integer> out = new java.util.LinkedHashMap<>();
        if (view == null || view.isEmpty()) {
            return out;
        }
        String[] p = view.split("\t", -1);
        for (int i = 2; i + 5 < p.length; i += 6) {
            if (p[i].isEmpty()) {
                break;
            }
            try {
                for (int k = 1; k <= 4; k++) {
                    Integer.parseInt(p[i + k]);
                }
                out.put(p[i], Integer.parseInt(p[i + 5]));
            } catch (NumberFormatException e) {
                break;
            }
        }
        return out;
    }

    private static final java.lang.reflect.Field ALARM_TABLE_FIELD = alarmTableField();

    private static java.lang.reflect.Field alarmTableField() {
        try {
            java.lang.reflect.Field f = com.inductiveautomation.factorypmi.application.components.alarm.AbstractAlarmTable.class.getDeclaredField("table");
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** The alarm table's own table (not the check box column beside it). */
    private static javax.swing.JTable innerTable(AlarmStatusTable t) {
        try {
            if (ALARM_TABLE_FIELD != null && ALARM_TABLE_FIELD.get(t) instanceof javax.swing.JTable) {
                return (javax.swing.JTable) ALARM_TABLE_FIELD.get(t);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // fall through
        }
        javax.swing.JTable[] best = {null};
        ClientScale.walk(t, c -> {
            if (c instanceof javax.swing.JTable && (best[0] == null || ((javax.swing.JTable) c).getColumnCount() > best[0].getColumnCount())) {
                best[0] = (javax.swing.JTable) c;
            }
        });
        return best[0];
    }

    private static Font scaled(Font f, double s) {
        return f == null ? null : f.deriveFont(Math.max(4f, (float) (f.getSize2D() * s)));
    }

    /** Table (PMITable) or Power Table (VisionAdvancedTable). */
    private static void grid(JComponent t, double s) {
        boolean power = t instanceof VisionAdvancedTable;
        GridState st = grids.get(t);
        if (s == 1) {
            if (st != null) {
                grids.remove(t);
                if (power) {
                    ((VisionAdvancedTable) t).setRowHeight(st.rowHeight);
                    if (st.headerFont != null) {
                        ((VisionAdvancedTable) t).setHeaderFont(st.headerFont);
                    }
                } else {
                    ((PMITable) t).setRowHeight(st.rowHeight);
                    if (st.headerFont != null) {
                        ((PMITable) t).setHeaderFont(st.headerFont);
                    }
                }
                t.revalidate();
            }
            return;
        }
        if (st == null) {
            st = power ? new GridState(((VisionAdvancedTable) t).getRowHeight(), ((VisionAdvancedTable) t).getHeaderFont())
                    : new GridState(((PMITable) t).getRowHeight(), ((PMITable) t).getHeaderFont());
            grids.put(t, st);
        }
        if (Math.abs(st.scale - s) < 0.01) {
            return;
        }
        st.scale = s;
        int rows = Math.max(6, (int) Math.round(st.rowHeight * s));
        if (power) {
            ((VisionAdvancedTable) t).setRowHeight(rows);
            if (st.headerFont != null) {
                ((VisionAdvancedTable) t).setHeaderFont(scaled(st.headerFont, s));
            }
        } else {
            ((PMITable) t).setRowHeight(rows);
            if (st.headerFont != null) {
                ((PMITable) t).setHeaderFont(scaled(st.headerFont, s));
            }
        }
        t.revalidate();
    }

    /** A spinner's own frame, editor and text field borders, and its arrow buttons' preferred sizes (own or null, natural). */
    private static final class SpinnerParts {
        javax.swing.border.Border outer;
        javax.swing.border.Border editor;
        javax.swing.border.Border field;
        final Map<AbstractButton, java.awt.Dimension[]> arrows = new WeakHashMap<>();
    }

    private static void spinner(javax.swing.JSpinner sp, SpinnerParts parts, double s) {
        JComponent editor = sp.getEditor();
        JComponent field = editor instanceof javax.swing.JSpinner.DefaultEditor ? ((javax.swing.JSpinner.DefaultEditor) editor).getTextField() : null;
        if (s >= 1) {
            sp.setBorder(parts.outer);
            editor.setBorder(parts.editor);
            if (field != null) {
                field.setBorder(parts.field);
            }
            parts.arrows.forEach((b, d) -> b.setPreferredSize(d[0]));
        } else {
            sp.setBorder(new javax.swing.border.LineBorder(FitText.LINE, 1));
            editor.setBorder(new javax.swing.border.EmptyBorder(0, 0, 0, 0));
            if (field != null) {
                int pad = (int) Math.round(3 * s);
                field.setBorder(new javax.swing.border.EmptyBorder(pad, pad + 1, pad, pad + 1));
            }
            parts.arrows.forEach((b, d) -> b.setPreferredSize(new java.awt.Dimension(Math.max(8, (int) Math.round(d[1].width * s)),
                    Math.max(5, (int) Math.round(d[1].height * s)))));
        }
        sp.revalidate();
    }

    private static void chart(PMIEasyChart c, double s) {
        ChartState st = charts.get(c);
        if (s == 1) {
            if (st != null) {
                charts.remove(c);
                Debug.log("chart restore: %d chart parts", st.parts.size());
                st.parts.forEach(InnerParts::setFonts);
                if (st.range != null) {
                    st.range.setPreferredSize(st.rangePrefSet ? st.rangePref : null);
                    st.range.setMinimumSize(st.rangeMinSet ? st.rangeMin : null);
                }
                if (st.slider != null) {
                    st.slider.setPreferredSize(st.sliderPrefSet ? st.sliderPref : null);
                    st.slider.setMinimumSize(st.sliderMinSet ? st.sliderMin : null);
                    st.slider.revalidate();
                }
                if (st.range != null) {
                    st.range.revalidate();
                }
                st.realtime.forEach((part, saved) -> {
                    part.setPreferredSize((java.awt.Dimension) saved[0]);
                    if (saved[2] != null) {
                        ((AbstractButton) part).setIcon((javax.swing.Icon) saved[2]);
                    }
                    part.revalidate();
                });
                st.spinners.forEach((sp, parts) -> spinner(sp, parts, 1));
                st.comboArrows.forEach((b, d) -> {
                    b.setPreferredSize(d[0]);
                    b.revalidate();
                });
                c.revalidate();
            }
            return;
        }
        boolean first = st == null;
        if (first) {
            st = new ChartState();
            charts.put(c, st);
        }
        // The Easy Chart's own font setters (setAxisLabelFont, ...) call updateConfig(), which rebuilds the chart from
        // its pen datasets and drops the pens the operator ticked. The live title and axes take a font without that.
        boolean[] fresh = {false};
        for (Object part : chartParts(c)) {
            if (!st.parts.containsKey(part)) {
                // Seen before anything was shrunk: its own fonts. An axis or title Vision builds later, while the
                // chart is small, copies the shrunk fonts, so it gets the chart's configured fonts instead.
                Font[] fonts = first ? fonts(part) : configuredFonts(c, part);
                if (fonts != null) {
                    st.parts.put(part, fonts);
                    fresh[0] = true;
                }
            }
        }
        // Vision scales the chart's own font with the window, and PMIEasyChart.setFont passes it on to the pen list and
        // the date range, so their text needs nothing here. Their sizes don't follow: the date range keeps its height.
        ChartState state = st;
        Object rt = privateField(c, "rtPanel");
        java.awt.Component realtimePanel = rt instanceof java.awt.Component ? (java.awt.Component) rt : null;
        ClientScale.walk(c, part -> {
            if (part instanceof PMIDateRange) {
                if (state.range != part) {
                    state.range = (PMIDateRange) part;
                    state.rangePrefSet = part.isPreferredSizeSet();
                    state.rangePref = part.getPreferredSize();
                    state.rangeMinSet = part.isMinimumSizeSet();
                    state.rangeMin = part.getMinimumSize();
                    fresh[0] = true;
                }
            } else if (part.getClass().getName().endsWith("$DateRangeSlider")) {
                if (state.slider != part) {
                    state.slider = part;
                    state.sliderPrefSet = part.isPreferredSizeSet();
                    state.sliderPref = part.getPreferredSize();
                    state.sliderMinSet = part.isMinimumSizeSet();
                    state.sliderMin = part.getMinimumSize();
                    fresh[0] = true;
                }
            } else if (part instanceof javax.swing.JSpinner && realtimePanel != null && SwingUtilities.isDescendingFrom(part, realtimePanel)
                    && !state.spinners.containsKey(part)) {
                javax.swing.JSpinner sp = (javax.swing.JSpinner) part;
                SpinnerParts parts = new SpinnerParts();
                parts.outer = sp.getBorder();
                parts.editor = sp.getEditor().getBorder();
                if (sp.getEditor() instanceof javax.swing.JSpinner.DefaultEditor) {
                    parts.field = ((javax.swing.JSpinner.DefaultEditor) sp.getEditor()).getTextField().getBorder();
                }
                for (java.awt.Component child : sp.getComponents()) {
                    if (child instanceof AbstractButton) {
                        AbstractButton b = (AbstractButton) child;
                        parts.arrows.put(b, new java.awt.Dimension[] {b.isPreferredSizeSet() ? b.getPreferredSize() : null, b.getPreferredSize()});
                    }
                }
                state.spinners.put(sp, parts);
                fresh[0] = true;
            } else if ((part instanceof javax.swing.JComboBox || part instanceof AbstractButton)
                    && realtimePanel != null && SwingUtilities.isDescendingFrom(part, realtimePanel)
                    && SwingUtilities.getAncestorOfClass(javax.swing.JSpinner.class, part) == null
                    && SwingUtilities.getAncestorOfClass(javax.swing.JComboBox.class, part) == null
                    && !state.realtime.containsKey(part)) {
                javax.swing.Icon icon = part instanceof AbstractButton ? ((AbstractButton) part).getIcon() : null;
                state.realtime.put(part, new Object[] {part.isPreferredSizeSet() ? part.getPreferredSize() : null,
                        part.getPreferredSize(), icon == null ? null : ScaledIcon.unwrap(icon)});
                if (part instanceof javax.swing.JComboBox) {
                    for (java.awt.Component child : part.getComponents()) {
                        if (child instanceof AbstractButton) {
                            AbstractButton b = (AbstractButton) child;
                            state.comboArrows.put(b, new java.awt.Dimension[] {b.isPreferredSizeSet() ? b.getPreferredSize() : null, b.getPreferredSize()});
                        }
                    }
                }
                fresh[0] = true;
            }
        });
        if (!fresh[0] && Math.abs(st.scale - s) < 0.01 && st.height == c.getHeight()) {
            return;
        }
        st.scale = s;
        st.height = c.getHeight();
        for (Map.Entry<Object, Font[]> e : st.parts.entrySet()) {
            Font[] original = e.getValue();
            Font[] small = new Font[original.length];
            for (int i = 0; i < original.length; i++) {
                small[i] = scaled(original[i], s);
            }
            setFonts(e.getKey(), small);
        }
        int sliderH = st.slider == null ? 0 : Math.max(14, (int) Math.round(st.sliderPref.height * s));
        boolean keepSlider = false;
        if (st.range != null) {
            // Its own layout gives the zoom bar (arrows, zoom icons) its full height first and the slider the rest.
            // The slider stays while the plot still gets at least half the chart; past that the panel is held to its
            // scaled height (zoom bar only), so a short chart keeps a plot.
            int zoomBar = st.slider == null ? st.rangePref.height : Math.max(0, st.rangePref.height - st.sliderPref.height);
            int withSlider = zoomBar + sliderH;
            keepSlider = st.slider != null && withSlider <= c.getHeight() / 2;
            int h = keepSlider ? withSlider : Math.max(24, (int) Math.round(st.rangePref.height * s));
            // Minimum too: when the chart is short of room its layout sizes the parts by their minimum.
            st.range.setPreferredSize(new java.awt.Dimension(st.rangePref.width, h));
            st.range.setMinimumSize(new java.awt.Dimension(Math.min(st.rangeMin.width, st.rangePref.width), Math.min(h, st.rangeMin.height)));
        }
        if (st.slider != null) {
            int h = keepSlider ? sliderH : Math.max(10, (int) Math.round(st.sliderPref.height * s));
            st.slider.setPreferredSize(new java.awt.Dimension(st.sliderPref.width, h));
            st.slider.setMinimumSize(new java.awt.Dimension(st.sliderMin.width, Math.min(h, st.sliderMin.height)));
            st.slider.revalidate();
        }
        // Realtime controls keep their pixel size in Vision (their text already follows the chart's font). The "Last"
        // spinner sizes itself from its text once its frame and arrows are smaller (a size forced on it cut the
        // number to a dot, since the arrows kept theirs).
        st.spinners.forEach((sp, parts) -> spinner(sp, parts, s));
        // The units list's arrow keeps its pixel size too, leaving "Minutes" no room ("Min..").
        st.comboArrows.forEach((b, d) -> {
            b.setPreferredSize(new java.awt.Dimension(Math.max(8, (int) Math.round(d[1].width * s)), Math.max(8, (int) Math.round(d[1].height * s))));
            b.revalidate();
        });
        st.realtime.forEach((part, saved) -> {
            java.awt.Dimension natural = (java.awt.Dimension) saved[1];
            part.setPreferredSize(new java.awt.Dimension(Math.max(12, (int) Math.round(natural.width * s)),
                    Math.max(10, (int) Math.round(natural.height * s))));
            if (saved[2] != null) {
                ((AbstractButton) part).setIcon(new ScaledIcon((javax.swing.Icon) saved[2], s));
            }
            part.revalidate();
        });
        Debug.log("chart scale %.2f height %d: %d chart parts, slider %s, %d realtime controls, %d spinners", s, c.getHeight(), st.parts.size(),
                keepSlider ? "kept" : "hidden", st.realtime.size(), st.spinners.size());
        if (st.range != null) {
            // setPreferredSize doesn't invalidate: the panels around the date range kept their cached size.
            st.range.revalidate();
        }
        c.revalidate();
    }

    private static void notes(PMICommentsPanel2 p, double s) {
        NotesState st = notes.get(p);
        if (s == 1) {
            if (st != null) {
                notes.remove(p);
                st.fonts.forEach(JComponent::setFont);
                st.icons.forEach(javax.swing.JLabel::setIcon);
                if (p.getPadding() != st.padding) {
                    p.setPadding(st.padding);
                }
                p.revalidate();
            }
            return;
        }
        boolean fresh = false;
        if (st == null) {
            st = new NotesState(p.getPadding());
            notes.put(p, st);
            fresh = true;
        }
        // The Add Note bar (collapsed) and the add panel (expanded): private fields of the panel.
        for (String name : new String[] {"showAddPanel", "addPanel"}) {
            Object root = privateField(p, name);
            if (!(root instanceof JComponent)) {
                continue;
            }
            java.util.List<JComponent> parts = new ArrayList<>();
            parts.add((JComponent) root);
            ClientScale.walk((JComponent) root, parts::add);
            for (JComponent part : parts) {
                if ((part instanceof javax.swing.JLabel || part instanceof AbstractButton || part instanceof javax.swing.text.JTextComponent)
                        && part.getFont() != null && !st.fonts.containsKey(part)) {
                    st.fonts.put(part, part.getFont());
                    if (part instanceof javax.swing.JLabel && ((javax.swing.JLabel) part).getIcon() != null) {
                        st.icons.put((javax.swing.JLabel) part, ScaledIcon.unwrap(((javax.swing.JLabel) part).getIcon()));
                    }
                    fresh = true;
                }
            }
        }
        // The notes keep the font they were built with, so neither the panel's box (its height can shrink far more
        // than its width) nor its font says how small the bar should be. It follows the whole client, like the
        // docked title bar and menus.
        VisionDesktop desktop = (VisionDesktop) SwingUtilities.getAncestorOfClass(VisionDesktop.class, p);
        double fs = desktop == null ? s : Math.min(1, ClientScale.scaleOf(desktop));
        if (!fresh && Math.abs(st.scale - fs) < 0.01) {
            return;
        }
        st.scale = fs;
        st.fonts.forEach((part, font) -> part.setFont(scaled(font, fs)));
        st.icons.forEach((label, icon) -> label.setIcon(new ScaledIcon(icon, fs)));
        int pad = Math.max(1, (int) Math.round(st.padding * fs));
        if (p.getPadding() != pad) {
            p.setPadding(pad);
        }
        p.revalidate();
        Debug.log("notes scale %.2f (box %.2f): %d parts, padding %d", fs, s, st.fonts.size(), pad);
    }

    private static void nstate(PMINStateButton p, double s) {
        Map<AbstractButton, javax.swing.border.Border> borders = nstates.get(p);
        if (s == 1) {
            if (borders != null) {
                nstates.remove(p);
                borders.forEach((b, border) -> {
                    b.setBorder(border);
                    if (p.getFont() != null) {
                        b.setFont(p.getFont());   // Vision's font for the panel, as it passes it on
                    }
                });
                p.revalidate();
            }
            return;
        }
        if (borders == null) {
            borders = new java.util.HashMap<>();
            nstates.put(p, borders);
        }
        Font base = p.getFont();
        for (java.awt.Component part : p.getComponents()) {
            if (!(part instanceof AbstractButton) || base == null) {
                continue;
            }
            AbstractButton b = (AbstractButton) part;
            javax.swing.border.Border own = borders.computeIfAbsent(b, x -> b.getBorder() instanceof FitText.ScaledBorder
                    ? ((FitText.ScaledBorder) b.getBorder()).inner : b.getBorder());
            if (own != null) {
                java.awt.Insets oi = own.getBorderInsets(b);
                java.awt.Insets si = new java.awt.Insets(Math.max(1, (int) Math.round(oi.top * s)), Math.max(1, (int) Math.round(oi.left * s)),
                        Math.max(1, (int) Math.round(oi.bottom * s)), Math.max(1, (int) Math.round(oi.right * s)));
                if (!(b.getBorder() instanceof FitText.ScaledBorder && ((FitText.ScaledBorder) b.getBorder()).insets.equals(si))) {
                    b.setBorder(new FitText.ScaledBorder(own, si));
                }
            }
            // Text: from Vision's font for the panel, shrunk at most a quarter until it fits (then "..." as in Vision).
            String text = b.getText();
            if (text == null || text.isEmpty() || text.regionMatches(true, 0, "<html", 0, 5) || b.getWidth() <= 0) {
                continue;
            }
            java.awt.Insets in = b.getInsets();
            int room = b.getWidth() - in.left - in.right - (b.getIcon() == null ? 0 : b.getIcon().getIconWidth() + b.getIconTextGap());
            float size = base.getSize2D();
            float floor = size * 0.75f;
            while (size > floor && FitText.textWidth(b, base.deriveFont(size), text) > room - 1) {
                size -= 0.25f;
            }
            if (b.getFont() == null || Math.abs(b.getFont().getSize2D() - size) > 0.01f) {
                b.setFont(base.deriveFont(size));
            }
        }
        p.revalidate();
    }

    /**
     * A Meter draws its dial with the component's size, but its numbers and value with fixed fonts (Label Font,
     * Value Font), so in a small client the numbers run into each other. Per meter: its own two fonts.
     */
    private static final Map<PMIMeter, Font[]> meters = new WeakHashMap<>();

    private static void meter(PMIMeter m, double s) {
        Font[] own = meters.get(m);
        if (s == 1) {
            if (own != null) {
                meters.remove(m);
                m.setLabelFont(own[0]);
                m.setValueFont(own[1]);
            }
            return;
        }
        if (own == null) {
            own = new Font[] {m.getLabelFont(), m.getValueFont()};
            meters.put(m, own);
        }
        Font label = own[0] == null ? null : scaled(own[0], s);
        Font value = own[1] == null ? null : scaled(own[1], s);
        if (label != null && (m.getLabelFont() == null || Math.abs(m.getLabelFont().getSize2D() - label.getSize2D()) > 0.01f)) {
            m.setLabelFont(label);
        }
        if (value != null && (m.getValueFont() == null || Math.abs(m.getValueFont().getSize2D() - value.getSize2D()) > 0.01f)) {
            m.setValueFont(value);
        }
    }

    /**
     * A Popup Calendar shows its date in a text field inside a frame; both keep the look and feel's border and margin,
     * and the field its own font, so a small client cut the date to a line. The frame's insets shrink with it, the
     * field keeps only side padding, and its font fits. Per component: the field's own border and font, the frame.
     */
    private static final Map<PMIDateTimePopupSelector, Object[]> dates = new WeakHashMap<>();

    private static void dateBox(PMIDateTimePopupSelector d, double s) {
        Object f = privateField(d, "display");
        if (!(f instanceof javax.swing.JTextField)) {
            return;
        }
        javax.swing.JTextField field = (javax.swing.JTextField) f;
        Object[] own = dates.get(d);
        if (s == 1) {
            if (own != null) {
                dates.remove(d);
                field.setBorder((javax.swing.border.Border) own[0]);
                // Vision's font for the component (it passes it on to the field), not the one seen first: the
                // client may have started small, with that already shrunk.
                field.setFont(d.getFont() != null ? d.getFont() : (Font) own[1]);
                d.setBorder((javax.swing.border.Border) own[2]);
                field.revalidate();
                d.revalidate();
            }
            return;
        }
        if (own == null) {
            own = new Object[] {field.getBorder(), field.getFont(), d.getBorder()};
            dates.put(d, own);
        }
        // Its frame (the look and feel's, around the field and the button) keeps its insets too: same painting,
        // insets that shrink with it.
        javax.swing.border.Border frame = (javax.swing.border.Border) own[2];
        if (frame != null) {
            java.awt.Insets oi = frame.getBorderInsets(d);
            java.awt.Insets si = new java.awt.Insets(Math.max(1, (int) Math.round(oi.top * s)), Math.max(1, (int) Math.round(oi.left * s)),
                    Math.max(1, (int) Math.round(oi.bottom * s)), Math.max(1, (int) Math.round(oi.right * s)));
            if (!(d.getBorder() instanceof FitText.ScaledBorder && ((FitText.ScaledBorder) d.getBorder()).insets.equals(si))) {
                d.setBorder(new FitText.ScaledBorder(frame, si));
            }
        }
        // The frame already draws the box, so the field only keeps some padding at the sides.
        int pad = (int) Math.round(3 * s);
        javax.swing.border.Border ours = new javax.swing.border.EmptyBorder(0, pad + 1, 0, pad + 1);
        if (!(field.getBorder() instanceof javax.swing.border.EmptyBorder)
                || !java.util.Objects.equals(field.getBorder().getBorderInsets(field), ours.getBorderInsets(field))) {
            field.setBorder(ours);
        }
        d.doLayout();
        // Vision's font for the component (already scaled with the window), shrunk until the line fits the field.
        Font base = d.getFont() != null ? d.getFont() : scaled((Font) own[1], s);
        java.awt.Insets in = field.getInsets();
        int room = field.getHeight() - in.top - in.bottom;
        float size = base.getSize2D();
        while (size > 2 && room > 0) {
            java.awt.FontMetrics fm = field.getFontMetrics(base.deriveFont(size));
            if (fm.getAscent() + fm.getDescent() <= room + 1) {
                break;
            }
            size -= 0.25f;
        }
        if (field.getFont() == null || Math.abs(field.getFont().getSize2D() - size) > 0.01f) {
            field.setFont(base.deriveFont(size));
        }
        field.revalidate();
        Debug.log("date box scale %.2f: box %dx%d frame %s field %dx%d room %d font %.2f", s, d.getWidth(), d.getHeight(),
                frame == null ? "none" : frame.getBorderInsets(d), field.getWidth(), field.getHeight(), room, size);
    }

    private static Object privateField(Object target, String name) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.debug("{} has no field {}", target.getClass().getSimpleName(), name, e);
            return null;
        }
    }

    /** The chart's configured title or axis fonts (Vision's properties), else the part's own. */
    private static Font[] configuredFonts(PMIEasyChart c, Object part) {
        Font[] own = fonts(part);
        if (own == null) {
            return null;
        }
        if (own.length == 2) {
            return new Font[] {c.getAxisLabelFont() != null ? c.getAxisLabelFont() : own[0],
                    c.getAxisTickLabelFont() != null ? c.getAxisTickLabelFont() : own[1]};
        }
        return new Font[] {c.getTitleFont() != null ? c.getTitleFont() : own[0]};
    }

    /** The chart's title and axes (JFreeChart objects, reached by reflection: Vision's copy of JFreeChart). */
    private static java.util.List<Object> chartParts(PMIEasyChart c) {
        java.util.List<Object> out = new ArrayList<>();
        try {
            if (CHART_FIELD == null) {
                return out;
            }
            Object chart = CHART_FIELD.get(c);
            if (chart == null) {
                return out;
            }
            // PMIEasyChart.chart is a ChartPanel (Swing); the JFreeChart with the title and axes is behind getChart().
            Object inside = call(chart, "getChart");
            if (inside != null) {
                chart = inside;
            }
            Object title = call(chart, "getTitle");
            if (title != null) {
                out.add(title);
            }
            Object plot = call(chart, "getPlot");
            java.util.List<Object> plots = new ArrayList<>();
            if (plot != null) {
                plots.add(plot);
                Object subs = call(plot, "getSubplots");
                if (subs instanceof java.util.List) {
                    plots.addAll((java.util.List<?>) subs);
                }
            }
            for (Object pl : plots) {
                for (String kind : new String[] {"Domain", "Range"}) {
                    Object count = call(pl, "get" + kind + "AxisCount");
                    int n = count instanceof Integer ? (Integer) count : 0;
                    for (int i = 0; i < n; i++) {
                        Object axis = pl.getClass().getMethod("get" + kind + "Axis", int.class).invoke(pl, i);
                        if (axis != null && !out.contains(axis)) {
                            out.add(axis);
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.debug("Easy Chart parts not readable", e);
        }
        return out;
    }

    private static final java.lang.reflect.Field CHART_FIELD = chartField();

    private static java.lang.reflect.Field chartField() {
        try {
            java.lang.reflect.Field f = PMIEasyChart.class.getDeclaredField("chart");
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.debug("PMIEasyChart.chart not found", e);
            return null;
        }
    }

    private static Object call(Object target, String method) throws ReflectiveOperationException {
        try {
            return target.getClass().getMethod(method).invoke(target);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /** A title's font, or an axis's label and tick label fonts. */
    private static Font[] fonts(Object part) {
        try {
            if (hasMethod(part, "getLabelFont")) {
                return new Font[] {(Font) call(part, "getLabelFont"), (Font) call(part, "getTickLabelFont")};
            }
            if (hasMethod(part, "getFont")) {
                return new Font[] {(Font) call(part, "getFont")};
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.debug("Font not readable on {}", part, e);
        }
        return null;
    }

    private static void setFonts(Object part, Font[] fonts) {
        try {
            if (fonts.length == 2) {
                if (fonts[0] != null) {
                    part.getClass().getMethod("setLabelFont", Font.class).invoke(part, fonts[0]);
                }
                if (fonts[1] != null) {
                    part.getClass().getMethod("setTickLabelFont", Font.class).invoke(part, fonts[1]);
                }
            } else if (fonts[0] != null) {
                part.getClass().getMethod("setFont", Font.class).invoke(part, fonts[0]);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.debug("Font not settable on {}", part, e);
        }
    }

    private static boolean hasMethod(Object o, String name) {
        try {
            o.getClass().getMethod(name);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    static void restoreAll() {
        restoring = true;
        try {
            for (PMITabStrip t : new ArrayList<>(tabs.keySet())) {
                tab(t, 1);
            }
        } finally {
            restoring = false;
        }
        for (AlarmStatusTable t : new ArrayList<>(tables.keySet())) {
            table(t, 1);
        }
        for (JComponent t : new ArrayList<>(grids.keySet())) {
            grid(t, 1);
        }
        for (PMIEasyChart c : new ArrayList<>(charts.keySet())) {
            chart(c, 1);
        }
        for (PMICommentsPanel2 p : new ArrayList<>(notes.keySet())) {
            notes(p, 1);
        }
        for (PMINStateButton p : new ArrayList<>(nstates.keySet())) {
            nstate(p, 1);
        }
        for (PMIMeter m : new ArrayList<>(meters.keySet())) {
            meter(m, 1);
        }
        for (PMIDateTimePopupSelector d : new ArrayList<>(dates.keySet())) {
            dateBox(d, 1);
        }
    }
}
