package io.github.bearinmindcat.visionscaling.client;

import com.inductiveautomation.factorypmi.application.DockingDesktopManager;
import com.inductiveautomation.factorypmi.application.FPMIWindow;
import com.inductiveautomation.factorypmi.application.VisionDesktop;
import com.inductiveautomation.factorypmi.application.components.util.FPMILayout;
import com.inductiveautomation.factorypmi.application.components.util.FPMI_LC;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import javax.swing.JComponent;
import javax.swing.JInternalFrame;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shrinks the whole client evenly when its window is smaller than full screen, like a picture.
 *
 * <p>Vision shrinks a window's relative components, but docked windows (a title bar, a menu) keep their pixel size,
 * and anchored components (a header bar or tab strip pinned to an edge) keep theirs too, so in a small window the
 * docks take most of the space and anchored parts overlap the shrinking rest. While the client is smaller than
 * its screen's full size, this scales each docked window's thickness by the same factor (Vision's dock layout uses
 * each docked window's current width or height) and lays anchored components out as relative ones (their layout
 * flags), and puts both back at full screen. The project itself is never changed.
 *
 * <p>"Screens bigger than the monitor": a project built for a bigger screen than the client has (a 1920 wide title
 * bar in a client 1536 wide, e.g. 1920 x 1200 at 125 % Windows scaling) is drawn shrunk even at full screen. Then the
 * docked windows' squeeze sets the client scale too, and every window Vision draws smaller than its design size gets
 * its anchored parts laid out as relative ones, so they shrink with the screen instead of running off the edge or
 * over the parts that do shrink.
 */
final class ClientScale {

    private static final Logger LOG = LoggerFactory.getLogger("VisionScalingFix");
    static final double FULL = 0.97;
    /** A container's aspect-ratio flags: what Vision does with a window of another shape. */
    private static final int AR_MASK = FPMILayout.AR_LEADING | FPMILayout.AR_TRAILING | FPMILayout.AR_OFF;
    /** Popup -> its own size, and the size this module gave it. */
    private static final Map<FPMIWindow, Dimension> popupSize = new WeakHashMap<>();
    private static final Map<FPMIWindow, Dimension> popupApplied = new WeakHashMap<>();
    private static final int ANCHORS = FPMILayout.ANCHOR_N | FPMILayout.ANCHOR_S | FPMILayout.ANCHOR_E
            | FPMILayout.ANCHOR_W | FPMILayout.CENTER_X | FPMILayout.CENTER_Y;

    /** Docked window -> its own thickness (height when docked north/south, width when east/west). */
    private static final Map<FPMIWindow, Integer> designThickness = new WeakHashMap<>();
    /** Anchored component -> its original flags and font ratios, while it is laid out as relative. */
    private static final Map<JComponent, Saved> saved = new WeakHashMap<>();
    /** A screen's top-level component -> its own aspect-ratio flags, while the screen position isn't Vision's. */
    private static final Map<JComponent, Integer> savedAr = new WeakHashMap<>();
    /** A screen's root container -> its own design size, while the box its content uses stands in for it. */
    private static final Map<JComponent, Point2D> savedDesign = new WeakHashMap<>();
    /** Where Vision keeps a container's design size (FPMILayout._getPrefSize). */
    private static final String PREF_SIZE = "vision.prefsize2d";
    private static boolean busy;

    private static final class Saved {
        final Integer flags;
        final Float ratioX;
        final Float ratioY;
        final java.awt.Font font;

        Saved(JComponent c, FPMI_LC lc) {
            flags = lc.getFlags();
            ratioX = lc.getFontRatioX();
            ratioY = lc.getFontRatioY();
            font = c.getFont();
        }

        /** Back to the anchored layout, with the font it had (Vision doesn't rescale fonts without ratios). */
        void restore(JComponent c, FPMI_LC lc) {
            int now = lc.getFlags() == null ? 0 : lc.getFlags();
            lc.setFlags((flags & ~AR_MASK) | (now & AR_MASK));
            lc.setFontRatioX(ratioX);
            lc.setFontRatioY(ratioY);
            if (font != null && (ratioX == null || ratioY == null)) {
                c.setFont(font);
            }
        }
    }

    private ClientScale() {
    }

    /**
     * What the client shows of its desktop, counting the room Vision's scroll bars take when they show. Vision grows
     * the desktop (and shows scroll bars) around a popup that runs past its edge; measured without that room, a popup
     * a pixel too tall made the title bar narrower, which moved the free area, which resized the popup, which took
     * the scroll bar away again: the client flipped between two layouts ten times a second while the popup was open.
     */
    static Dimension visibleSize(VisionDesktop desktop) {
        JScrollPane sp = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, desktop);
        if (sp == null) {
            return desktop.getSize();
        }
        Dimension d = sp.getViewport().getExtentSize();
        if (sp.getVerticalScrollBar() != null && sp.getVerticalScrollBar().isVisible()) {
            d.width += sp.getVerticalScrollBar().getWidth();
        }
        if (sp.getHorizontalScrollBar() != null && sp.getHorizontalScrollBar().isVisible()) {
            d.height += sp.getHorizontalScrollBar().getHeight();
        }
        return d;
    }

    /** The client's size as a fraction of its full-screen size (at most 1). */
    static double scaleOf(VisionDesktop desktop) {
        Window w = SwingUtilities.getWindowAncestor(desktop);
        if (w == null || !w.isShowing()) {
            return 1;
        }
        Dimension visible = visibleSize(desktop);
        if (visible.width <= 0 || visible.height <= 0) {
            return 1;
        }
        GraphicsConfiguration gc = w.getGraphicsConfiguration();
        Rectangle screen = gc.getBounds();
        Insets si = Toolkit.getDefaultToolkit().getScreenInsets(gc);
        // Full size: the screen's work area minus what the window itself takes (frame, menu bar, banners).
        double fullW = screen.width - si.left - si.right - (w.getWidth() - visible.width);
        double fullH = screen.height - si.top - si.bottom - (w.getHeight() - visible.height);
        if (fullW <= 0 || fullH <= 0) {
            return 1;
        }
        return Math.min(1, Math.min(visible.width / fullW, visible.height / fullH));
    }

    /**
     * The client scale the fixes use: the window's size against full screen and, with "Screens bigger than the
     * monitor", also how much the docked windows are squeezed along their length (a client narrower than the title
     * bar was built).
     */
    static double clientScale(VisionDesktop desktop) {
        double s = scaleOf(desktop);
        if (Settings.on(Settings.Fix.BIG_SCREENS)) {
            s = Math.min(s, dockSqueeze(desktop));
        }
        return s;
    }

    /** A window's design size (its root container's), or null when Vision hasn't set it. */
    static Point2D designOf(FPMIWindow win) {
        Container root = win.getRootContainer();
        if (!(root instanceof JComponent)) {
            return null;
        }
        Point2D own = savedDesign.get(root);
        Point2D d = own != null ? own : FPMILayout._getPrefSize((JComponent) root);
        return d != null && d.getX() > 0 && d.getY() > 0 ? d : null;
    }

    /**
     * The part of a window's design its components use: from the top left corner to the farthest right and bottom
     * edges of its root container's components, within the design (components left outside it never showed).
     */
    static Point2D contentOf(FPMIWindow win) {
        Container root = win.getRootContainer();
        Point2D d = designOf(win);
        if (root == null || d == null) {
            return null;
        }
        double right = 0;
        double bottom = 0;
        for (Component child : root.getComponents()) {
            if (!(child instanceof JComponent)) {
                continue;
            }
            Rectangle2D b;
            try {
                b = FPMILayout.getPreferredBounds((JComponent) child);
            } catch (RuntimeException e) {
                b = null;
            }
            if (b == null || b.getWidth() <= 0 || b.getHeight() <= 0) {
                continue;
            }
            right = Math.max(right, b.getMaxX());
            bottom = Math.max(bottom, b.getMaxY());
        }
        if (right <= 0 || bottom <= 0) {
            return d;
        }
        return new Point2D.Double(Math.min(right, d.getX()), Math.min(bottom, d.getY()));
    }

    /**
     * While a screen's anchored parts are laid out as relative ones, its design size becomes the box its content
     * uses, so the screen shrinks only as far as its content needs. A screen built 1937 x 1210 with everything in
     * its top left 1648 x 893 fits a 1769 x 929 main window at full size; measured by its design size it was drawn at
     * 77 %. Content that fits is drawn at full size (the design becomes the window's own size). Off: Vision's own.
     */
    private static boolean contentDesign(FPMIWindow win, boolean on) {
        Container root = win.getRootContainer();
        if (!(root instanceof JComponent)) {
            return false;
        }
        JComponent r = (JComponent) root;
        Point2D own = savedDesign.get(r);
        if (!on) {
            if (own == null) {
                return false;
            }
            savedDesign.remove(r);
            r.putClientProperty(PREF_SIZE, own);
            invalidate(r);
            return true;
        }
        Point2D content = contentOf(win);
        if (content == null || r.getWidth() <= 0 || r.getHeight() <= 0) {
            return false;
        }
        double fit = Math.min(1, Math.min(r.getWidth() / content.getX(), r.getHeight() / content.getY()));
        Point2D target = fit < 1 ? content : new Point2D.Double(r.getWidth(), r.getHeight());
        if (own == null) {
            own = FPMILayout._getPrefSize(r);
            if (own == null) {
                return false;
            }
            savedDesign.put(r, own);
        }
        Object now = r.getClientProperty(PREF_SIZE);
        if (now instanceof Point2D && Math.abs(((Point2D) now).getX() - target.getX()) < 0.5
                && Math.abs(((Point2D) now).getY() - target.getY()) < 0.5) {
            return false;
        }
        r.putClientProperty(PREF_SIZE, target);
        invalidate(r);
        if (Debug.ON) {
            Debug.log("  window %s content %s fit %.3f design now %s", win.getPath(), content, fit, target);
        }
        return true;
    }

    /** How much smaller than its design size Vision draws a window's screen (at most 1; 1 when unknown). */
    static double drawnScale(FPMIWindow win) {
        Container root = win.getRootContainer();
        Point2D d = designOf(win);
        if (d == null || root.getWidth() <= 0 || root.getHeight() <= 0) {
            return 1;
        }
        return Math.min(1, Math.min(root.getWidth() / d.getX(), root.getHeight() / d.getY()));
    }

    /** Whether a component is in a docked window squeezed along its length ("Screens bigger than the monitor"). */
    static boolean inSqueezedDock(Component c, VisionDesktop desktop) {
        if (!Settings.on(Settings.Fix.BIG_SCREENS)) {
            return false;
        }
        FPMIWindow win = (FPMIWindow) SwingUtilities.getAncestorOfClass(FPMIWindow.class, c);
        return win != null && win.getDockPosition() != FPMIWindow.DOCK_FLOAT && squeeze(desktop, win) < FULL;
    }

    /** The most squeezed docked window's squeeze (at most 1). */
    static double dockSqueeze(VisionDesktop desktop) {
        double s = 1;
        for (JInternalFrame f : desktop.getAllFrames()) {
            if (f instanceof FPMIWindow && f.isVisible() && ((FPMIWindow) f).getDockPosition() != FPMIWindow.DOCK_FLOAT) {
                s = Math.min(s, squeeze(desktop, (FPMIWindow) f));
            }
        }
        return s;
    }

    /**
     * How much a docked window is squeezed along its length (at most 1): a title or bottom bar against the client's
     * width, a side menu against the height the title and bottom bars leave it. Its thickness doesn't count: that is
     * what this module scales. A side menu that fits isn't squeezed, so it keeps its size beside a squeezed title bar.
     */
    static double squeeze(VisionDesktop desktop, FPMIWindow win) {
        int pos = win.getDockPosition();
        Point2D d = designOf(win);
        Dimension visible = visibleSize(desktop);
        if (pos == FPMIWindow.DOCK_FLOAT || d == null || visible.width <= 0 || visible.height <= 0) {
            return 1;
        }
        if (pos == FPMIWindow.DOCK_NORTH || pos == FPMIWindow.DOCK_SOUTH) {
            return Math.min(1, visible.width / d.getX());
        }
        int left = visible.height;
        for (JInternalFrame f : desktop.getAllFrames()) {
            if (f instanceof FPMIWindow && f.isVisible()) {
                int p = ((FPMIWindow) f).getDockPosition();
                if (p == FPMIWindow.DOCK_NORTH || p == FPMIWindow.DOCK_SOUTH) {
                    left -= f.getHeight();
                }
            }
        }
        return left <= 0 ? 1 : Math.min(1, left / d.getY());
    }

    private static final java.util.Set<VisionDesktop> scheduled = java.util.Collections.newSetFromMap(new WeakHashMap<>());

    /** Updates a desktop after the current layout pass, once however many events ask for it. */
    static void schedule(VisionDesktop desktop) {
        if (desktop != null && scheduled.add(desktop)) {
            SwingUtilities.invokeLater(() -> {
                scheduled.remove(desktop);
                update(desktop);
            });
        }
    }

    static void update(VisionDesktop desktop) {
        if (busy || desktop == null) {
            return;
        }
        busy = true;
        try {
            double s = clientScale(desktop);
            boolean small = s < FULL;
            boolean big = Settings.on(Settings.Fix.BIG_SCREENS);
            double screen = scaleOf(desktop);
            boolean docks = Settings.on(Settings.Fix.DOCKS);
            boolean anchoredFix = Settings.on(Settings.Fix.ANCHORED);
            boolean popups = small && Settings.on(Settings.Fix.POPUPS);
            if (Debug.ON) {
                Debug.log("update: client scale %.3f (window %.3f, docks %.3f)", s, screen, dockSqueeze(desktop));
            }
            Settings.Position position = Settings.position();
            boolean changed = false;
            for (JInternalFrame f : desktop.getAllFrames()) {
                if (!(f instanceof FPMIWindow)) {
                    continue;
                }
                FPMIWindow win = (FPMIWindow) f;
                // Each docked window shrinks with the client, and with "Screens bigger than the monitor" also by
                // its own squeeze (a title bar built wider than the client); a side menu that fits keeps its width.
                double thick = big ? Math.min(screen, squeeze(desktop, win)) : screen;
                changed |= dock(win, docks && thick < FULL ? thick : 1);
                // A screen moved or stretched as one picture: its anchored parts go with it. Docked windows too (a
                // menu docked at the side of a tall window goes to the top, like the screen beside it).
                boolean moved = position != Settings.Position.CENTER;
                // A screen drawn smaller than it was built (a small client, or a big screen at full screen): its
                // anchored parts would keep their full size while the rest shrinks.
                boolean shrunk = small || (big && drawnScale(win) < FULL);
                if (Debug.ON) {
                    Debug.log("  window %s design %s drawn %.3f shrunk %s", win.getPath(), designOf(win), drawnScale(win), shrunk);
                }
                boolean relative = (anchoredFix && shrunk) || moved;
                changed |= anchors(win, relative);
                // A screen (not a docked window, whose thickness is scaled above) then shrinks only as far as its
                // content needs, not as far as its design size says.
                changed |= contentDesign(win, anchoredFix && shrunk && win.getDockPosition() == FPMIWindow.DOCK_FLOAT);
                changed |= position(win, moved ? position : Settings.Position.CENTER);
                if (win.getRootContainer() != null) {
                    walk(win.getRootContainer(), c -> {
                        if (InnerParts.handles(c)) {
                            SwingUtilities.invokeLater(() -> InnerParts.fit(c));
                        }
                    });
                }
            }
            if (changed && desktop.getDesktopManager() instanceof DockingDesktopManager) {
                ((DockingDesktopManager) desktop.getDesktopManager()).layoutDocks();
            }
            // Popups fit the area the docks leave once they have their new thickness (measured before, a popup was
            // fitted to the old area and the next pass moved it again).
            Rectangle area = freeArea(desktop);
            for (JInternalFrame f : desktop.getAllFrames()) {
                if (f instanceof FPMIWindow) {
                    changed |= popup((FPMIWindow) f, area, popups);
                }
            }
            if (changed) {
                desktop.revalidate();
                desktop.repaint();
            }
        } catch (Throwable t) {
            LOG.debug("Could not scale the client", t);
        } finally {
            busy = false;
        }
    }

    /** Sets a docked window's thickness to its own times the factor; returns whether it changed. */
    private static boolean dock(FPMIWindow win, double factor) {
        int pos = win.getDockPosition();
        if (pos == FPMIWindow.DOCK_FLOAT) {
            return false;
        }
        boolean vertical = pos == FPMIWindow.DOCK_NORTH || pos == FPMIWindow.DOCK_SOUTH;
        Integer design = designThickness.get(win);
        if (design == null) {
            design = vertical ? win.getHeight() : win.getWidth();
            if (design <= 0) {
                return false;
            }
            designThickness.put(win, design);
        }
        int target = Math.max(1, (int) Math.round(design * factor));
        int current = vertical ? win.getHeight() : win.getWidth();
        if (current == target) {
            return false;
        }
        if (vertical) {
            win.setSize(win.getWidth(), target);
        } else {
            win.setSize(target, win.getHeight());
        }
        return true;
    }

    /** Lays a window's anchored components out as relative ones (on) or as before (off). */
    private static boolean anchors(FPMIWindow win, boolean on) {
        Container root = win.getRootContainer();
        if (root == null) {
            return false;
        }
        boolean[] changed = {false};
        walk(root, c -> {
            FPMI_LC lc = FitText.constraints(c);
            if (lc == null || lc.getFlags() == null) {
                return;
            }
            Saved was = saved.get(c);
            if (on && was == null && (lc.getFlags() & FPMILayout.SCALE_RELATIVE) == 0) {
                Rectangle2D design = FPMILayout.getPreferredBounds(c);
                saved.put(c, new Saved(c, lc));
                lc.setFlags((lc.getFlags() & ~ANCHORS) | FPMILayout.SCALE_RELATIVE);
                // Relative components scale their font with them; anchored ones may have no font ratios yet.
                if ((lc.getFontRatioX() == null || lc.getFontRatioY() == null) && c.getFont() != null
                        && design != null && design.getWidth() > 0 && design.getHeight() > 0
                        && !Boolean.TRUE.equals(lc.getDisableFontScale())) {
                    float size = c.getFont().getSize2D();
                    lc.setFontRatioX((float) (size / design.getWidth()));
                    lc.setFontRatioY((float) (size / design.getHeight()));
                }
                invalidate(c);
                changed[0] = true;
            } else if (!on && was != null) {
                saved.remove(c);
                FitText.release(c);
                was.restore(c, lc);
                invalidate(c);
                changed[0] = true;
            }
        });
        if (changed[0]) {
            root.revalidate();
            root.repaint();
        }
        return changed[0];
    }

    /**
     * Where a window's screen goes when the window's shape isn't the screen's. Vision fits the screen into the
     * largest box of its own proportions and centers that box; each relative component of the root container picks
     * its box with its aspect-ratio flags (leading = top or left, off = the whole window, stretched). Only the root's
     * own components change: nested containers place their contents with the same flags, and changing those there
     * pulls the contents out of their panels.
     */
    private static boolean position(FPMIWindow win, Settings.Position position) {
        Container root = win.getRootContainer();
        if (root == null) {
            return false;
        }
        int want = position == Settings.Position.TOP_LEFT ? FPMILayout.AR_LEADING
                : position == Settings.Position.STRETCH ? FPMILayout.AR_OFF : -1;
        boolean changed = false;
        for (Component child : root.getComponents()) {
            if (!(child instanceof JComponent)) {
                continue;
            }
            JComponent c = (JComponent) child;
            FPMI_LC lc = FitText.constraints(c);
            if (lc == null || lc.getFlags() == null) {
                continue;
            }
            int flags = lc.getFlags();
            Integer own = savedAr.get(c);
            int target = flags;
            if (want >= 0) {
                if (own == null) {
                    savedAr.put(c, flags & AR_MASK);
                }
                target = (flags & ~AR_MASK) | want;
            } else if (own != null) {
                savedAr.remove(c);
                target = (flags & ~AR_MASK) | own;
            }
            if (target != flags) {
                lc.setFlags(target);
                invalidate(c);
                changed = true;
            }
        }
        if (changed) {
            root.revalidate();
            root.repaint();
        }
        return changed;
    }

    private static void invalidate(JComponent c) {
        c.invalidate();
        if (c.getParent() != null) {
            c.getParent().invalidate();
        }
    }

    interface Visitor {
        void visit(JComponent c);
    }

    static void walk(Container parent, Visitor v) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JComponent) {
                v.visit((JComponent) child);
            }
            if (child instanceof Container) {
                walk((Container) child, v);
            }
        }
    }

    /** The desktop area left for screens and popups: the maximized main window's bounds, else what is visible. */
    private static Rectangle freeArea(VisionDesktop desktop) {
        // What is visible of the desktop (Vision grows the desktop around a popup that doesn't fit, so the
        // desktop and the main window can be larger than the client window).
        JScrollPane sp = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, desktop);
        Rectangle view = sp != null ? sp.getViewport().getViewRect() : new Rectangle(desktop.getSize());
        Dimension visible = visibleSize(desktop);   // with the room scroll bars take, so the area doesn't flip with them
        view.width = visible.width;
        view.height = visible.height;
        for (JInternalFrame f : desktop.getAllFrames()) {
            if (f instanceof FPMIWindow && f.isVisible() && ((FPMIWindow) f).getDockPosition() != FPMIWindow.DOCK_FLOAT) {
                // Leave out the docked windows.
                Rectangle d = f.getBounds();
                switch (((FPMIWindow) f).getDockPosition()) {
                    case FPMIWindow.DOCK_NORTH: { int top = Math.max(view.y, d.y + d.height); view.height -= top - view.y; view.y = top; break; }
                    case FPMIWindow.DOCK_SOUTH: view.height = Math.min(view.height, d.y - view.y); break;
                    case FPMIWindow.DOCK_WEST: { int left = Math.max(view.x, d.x + d.width); view.width -= left - view.x; view.x = left; break; }
                    case FPMIWindow.DOCK_EAST: view.width = Math.min(view.width, d.x - view.x); break;
                    default: break;
                }
            }
        }
        return view;
    }

    /** Popups: a floating window bigger than the free area shrinks to fit it (centered), and gets its size back. */
    private static boolean popup(FPMIWindow win, Rectangle area, boolean on) {
        if (win.getDockPosition() != FPMIWindow.DOCK_FLOAT || win.isMaximum() || !win.isVisible()) {
            return false;
        }
        Dimension now = win.getSize();
        if (now.width <= 0 || now.height <= 0) {
            return false;   // not sized by Vision yet; it is fitted on its next resize
        }
        Dimension applied = popupApplied.get(win);
        if (applied != null && !applied.equals(now)) {
            popupApplied.remove(win);      // resized since (by the user or the project): that is its size now
            popupSize.put(win, now);
            applied = null;
        }
        Dimension own = popupSize.computeIfAbsent(win, w -> new Dimension(now));
        if (own.width <= 0 || own.height <= 0 || area.width <= 0 || area.height <= 0) {
            return false;
        }
        double fit = Math.min(1, Math.min(area.width / (double) own.width, area.height / (double) own.height));
        if (on && fit < 0.99) {
            Dimension target = new Dimension(Math.max(60, (int) Math.floor(own.width * fit)), Math.max(40, (int) Math.floor(own.height * fit)));
            if (target.equals(now)) {
                return false;
            }
            int dw = target.width - now.width;
            int dh = target.height - now.height;
            if (applied != null && dw >= 0 && dh >= 0 && dw <= 2 && dh <= 2) {
                // A pixel or two more room: rounding as the docks settle. It still shrinks when it has to (so it
                // never runs past the edge), but it doesn't grow back for that, which flipped it to and fro.
                keepInside(win, area);
                return false;
            }
            boolean first = applied == null;
            win.setSize(target);
            if (first) {
                // The first time: centered in the visible area, as Vision centers a popup it opens.
                win.setLocation(area.x + Math.max(0, (area.width - target.width) / 2), area.y + Math.max(0, (area.height - target.height) / 2));
            } else {
                keepInside(win, area);   // where the operator put it, still in view
            }
            popupApplied.put(win, target);
            return true;
        }
        if (applied != null) {
            popupApplied.remove(win);
            win.setSize(own);
            keepInside(win, area);
            return true;
        }
        return false;
    }

    /** Moves a window only as far as needed to keep it inside the area. */
    private static void keepInside(FPMIWindow win, Rectangle area) {
        int x = Math.max(area.x, Math.min(win.getX(), area.x + area.width - win.getWidth()));
        int y = Math.max(area.y, Math.min(win.getY(), area.y + area.height - win.getHeight()));
        if (x != win.getX() || y != win.getY()) {
            win.setLocation(x, y);
        }
    }

    /** Back to Vision's own layout everywhere (module removed). */
    static void restoreAll() {
        for (FPMIWindow win : new ArrayList<>(designThickness.keySet())) {
            dock(win, 1);
        }
        for (Map.Entry<JComponent, Saved> e : new ArrayList<>(saved.entrySet())) {
            FPMI_LC lc = FPMILayout.getLayoutConstraints(e.getKey());
            if (lc != null) {
                e.getValue().restore(e.getKey(), lc);
                invalidate(e.getKey());
            }
        }
        saved.clear();
        for (Map.Entry<JComponent, Integer> e : new ArrayList<>(savedAr.entrySet())) {
            FPMI_LC lc = FitText.constraints(e.getKey());
            if (lc != null && lc.getFlags() != null) {
                lc.setFlags((lc.getFlags() & ~AR_MASK) | e.getValue());
                invalidate(e.getKey());
            }
        }
        savedAr.clear();
        for (Map.Entry<JComponent, Point2D> e : new ArrayList<>(savedDesign.entrySet())) {
            e.getKey().putClientProperty(PREF_SIZE, e.getValue());
            invalidate(e.getKey());
        }
        savedDesign.clear();
        designThickness.clear();
        for (Map.Entry<FPMIWindow, Dimension> e : new ArrayList<>(popupApplied.entrySet())) {
            Dimension own = popupSize.get(e.getKey());
            if (own != null && e.getValue().equals(e.getKey().getSize())) {
                e.getKey().setSize(own);
            }
        }
        popupApplied.clear();
        popupSize.clear();
    }
}
