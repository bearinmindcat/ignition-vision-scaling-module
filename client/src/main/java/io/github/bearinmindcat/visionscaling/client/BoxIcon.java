package io.github.bearinmindcat.visionscaling.client;

import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.image.BufferedImage;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.ButtonModel;
import javax.swing.Icon;
import javax.swing.JCheckBox;
import javax.swing.JRadioButton;
import javax.swing.UIManager;
import javax.swing.plaf.synth.SynthContext;
import javax.swing.plaf.synth.SynthPainter;
import javax.swing.plaf.synth.SynthUI;

/**
 * A check box's box (or a radio button's circle) drawn smaller.
 *
 * <p>Ignition's look and feel (Synthetica) doesn't draw the box as an icon: the button's style icon is a blank
 * placeholder that only reserves the space, and the look and feel's painter draws the box image there as part of the
 * background, and only while the button has no icon of its own. So the box can't be wrapped and shrunk; instead this
 * icon (set as the button's own, which turns the painter's box off) paints a hidden check box of the same kind and
 * state (selected, enabled, under the mouse, pressed) at full size through a scaled Graphics.
 */
final class BoxIcon implements Icon {
    private static AbstractButton checkProxy;
    private static AbstractButton radioProxy;
    private static Object proxyLaf;

    final boolean radio;
    final double scale;
    final int baseWidth;
    final int baseHeight;

    BoxIcon(boolean radio, double scale, int baseWidth, int baseHeight) {
        this.radio = radio;
        this.scale = scale;
        this.baseWidth = baseWidth;
        this.baseHeight = baseHeight;
    }

    private static AbstractButton proxy(boolean radio) {
        Object laf = UIManager.getLookAndFeel();
        if (laf != proxyLaf) {
            checkProxy = null;
            radioProxy = null;
            proxyLaf = laf;
        }
        AbstractButton p = radio ? radioProxy : checkProxy;
        if (p == null) {
            p = radio ? new JRadioButton() : new JCheckBox();
            p.setOpaque(false);
            p.setFocusable(false);
            p.setRolloverEnabled(true);
            p.setBorder(BorderFactory.createEmptyBorder());
            p.setMargin(new Insets(0, 0, 0, 0));
            p.setText(null);
            if (radio) {
                radioProxy = p;
            } else {
                checkProxy = p;
            }
        }
        return p;
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        AbstractButton p = proxy(radio);
        int bits = 0;
        if (c instanceof AbstractButton) {
            AbstractButton b = (AbstractButton) c;
            ButtonModel m = b.getModel();
            bits = (b.isEnabled() ? 1 : 0) | (m.isSelected() ? 2 : 0) | (m.isRollover() ? 4 : 0) | (m.isArmed() ? 8 : 0) | (m.isPressed() ? 16 : 0);
        }
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            // Drawn in device pixels (a client at 125 % display scaling has a 1.25 transform here).
            double dev = Math.max(1, g2.getTransform().getScaleX());
            int tw = Math.max(1, (int) Math.round(baseWidth * scale * dev));
            int th = Math.max(1, (int) Math.round(baseHeight * scale * dev));
            String key = radio + ":" + bits + ":" + tw + "x" + th + ":" + dev;
            BufferedImage small = CACHE.get(key);
            if (small == null) {
                ButtonModel pm = p.getModel();
                p.setEnabled((bits & 1) != 0);
                pm.setSelected((bits & 2) != 0);
                pm.setRollover((bits & 4) != 0);
                pm.setArmed((bits & 8) != 0);
                pm.setPressed((bits & 16) != 0);
                p.setSize(baseWidth, baseHeight);
                BufferedImage full = new BufferedImage((int) Math.ceil(baseWidth * dev), (int) Math.ceil(baseHeight * dev), BufferedImage.TYPE_INT_ARGB);
                Graphics2D fg = full.createGraphics();
                try {
                    fg.scale(dev, dev);
                    paintBox(p, fg);
                } finally {
                    fg.dispose();
                }
                // Area-averaged, so a box's 1 px outline stays whole (only lighter) instead of breaking up.
                small = shrink(full, tw, th);
                if (CACHE.size() > 64) {
                    CACHE.clear();
                }
                CACHE.put(key, small);
            }
            g2.translate(x, y);
            g2.scale(1 / dev, 1 / dev);
            g2.drawImage(small, 0, 0, null);
        } finally {
            g2.dispose();
        }
    }

    private static final java.util.Map<String, BufferedImage> CACHE = new java.util.HashMap<>();

    /**
     * Only the look and feel's box: its painter, called directly. Painting the whole hidden button here would run
     * Synth's text painting inside the real button's (this icon is painted from there), and that keeps its layout
     * rectangles in shared static fields: the real button's text was then drawn where the hidden one's would go.
     */
    private void paintBox(AbstractButton p, Graphics2D g) {
        if (p.getUI() instanceof SynthUI) {
            SynthContext context = ((SynthUI) p.getUI()).getContext(p);
            SynthPainter painter = context.getStyle().getPainter(context);
            if (painter != null) {
                g.setFont(p.getFont());
                if (radio) {
                    painter.paintRadioButtonBackground(context, g, 0, 0, baseWidth, baseHeight);
                } else {
                    painter.paintCheckBoxBackground(context, g, 0, 0, baseWidth, baseHeight);
                }
                return;
            }
        }
        p.paint(g);
    }

    /** Box-filter downscale (premultiplied alpha): each target pixel averages the source area it covers. */
    static BufferedImage shrink(BufferedImage src, int tw, int th) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        int[] in = src.getRGB(0, 0, sw, sh, null, 0, sw);
        int[] out = new int[tw * th];
        double fx = (double) sw / tw;
        double fy = (double) sh / th;
        for (int ty = 0; ty < th; ty++) {
            double y0 = ty * fy;
            double y1 = y0 + fy;
            for (int tx = 0; tx < tw; tx++) {
                double x0 = tx * fx;
                double x1 = x0 + fx;
                double a = 0, r = 0, gr = 0, b = 0, area = 0;
                for (int sy = (int) y0; sy < Math.min(sh, Math.ceil(y1)); sy++) {
                    double wy = Math.min(y1, sy + 1) - Math.max(y0, sy);
                    for (int sx = (int) x0; sx < Math.min(sw, Math.ceil(x1)); sx++) {
                        double w = wy * (Math.min(x1, sx + 1) - Math.max(x0, sx));
                        int px = in[sy * sw + sx];
                        double pa = ((px >>> 24) & 255) / 255.0;
                        a += pa * w;
                        r += ((px >> 16) & 255) * pa * w;
                        gr += ((px >> 8) & 255) * pa * w;
                        b += (px & 255) * pa * w;
                        area += w;
                    }
                }
                if (area <= 0 || a <= 0) {
                    continue;
                }
                int oa = (int) Math.round(a / area * 255);
                out[ty * tw + tx] = (oa << 24) | ((int) Math.round(r / a) << 16) | ((int) Math.round(gr / a) << 8) | (int) Math.round(b / a);
            }
        }
        BufferedImage dst = new BufferedImage(tw, th, BufferedImage.TYPE_INT_ARGB);
        dst.setRGB(0, 0, tw, th, out, 0, tw);
        return dst;
    }

    @Override
    public int getIconWidth() {
        return Math.max(1, (int) Math.round(baseWidth * scale));
    }

    @Override
    public int getIconHeight() {
        return Math.max(1, (int) Math.round(baseHeight * scale));
    }
}
