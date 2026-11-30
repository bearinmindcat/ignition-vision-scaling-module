package io.github.bearinmindcat.visionscaling.client;

import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.Icon;

/**
 * Draws another icon smaller. Vision lays out icons at their pixel size (a check box's box, the Add Note bar's plus
 * sign), so in a small client they stay full size beside text that has shrunk. The wrapped icon still paints itself
 * (a look-and-feel check box icon reads the button's state), only through a scaled Graphics.
 */
final class ScaledIcon implements Icon {
    final Icon base;
    final double scale;

    ScaledIcon(Icon base, double scale) {
        this.base = base;
        this.scale = scale;
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.translate(x, y);
            g2.scale(scale, scale);
            base.paintIcon(c, g2, 0, 0);
        } finally {
            g2.dispose();
        }
    }

    @Override
    public int getIconWidth() {
        return Math.max(1, (int) Math.round(base.getIconWidth() * scale));
    }

    @Override
    public int getIconHeight() {
        return Math.max(1, (int) Math.round(base.getIconHeight() * scale));
    }

    /** The original icon behind any ScaledIcon layers. */
    static Icon unwrap(Icon icon) {
        while (icon instanceof ScaledIcon) {
            icon = ((ScaledIcon) icon).base;
        }
        return icon;
    }
}
