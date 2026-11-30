package io.github.bearinmindcat.visionscaling.client;

import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.plaf.ComponentUI;
import javax.swing.plaf.synth.SynthContext;
import javax.swing.plaf.synth.SynthIcon;
import javax.swing.plaf.synth.SynthUI;

/**
 * Draws another icon smaller. Vision lays out icons at their pixel size (a check box's box, the Add Note bar's plus
 * sign), so in a small client they stay full size beside text that has shrunk. The wrapped icon still paints itself,
 * only through a scaled Graphics.
 *
 * <p>Ignition's look and feel (Synthetica, built on Synth) draws check boxes and radio buttons with icons that read
 * the button's state (selected, under the mouse, disabled) from a {@link SynthContext}, and paint nothing without
 * one. So this is a {@link SynthIcon} too: the look and feel hands it the context and it passes that on.
 */
final class ScaledIcon implements SynthIcon {
    final Icon base;
    final double scale;

    ScaledIcon(Icon base, double scale) {
        this.base = base;
        this.scale = scale;
    }

    @Override
    public void paintIcon(SynthContext context, Graphics g, int x, int y, int w, int h) {
        Graphics2D g2 = scaled(g, x, y);
        try {
            if (base instanceof SynthIcon && context != null) {
                SynthIcon s = (SynthIcon) base;
                s.paintIcon(context, g2, 0, 0, s.getIconWidth(context), s.getIconHeight(context));
            } else {
                base.paintIcon(context == null ? null : context.getComponent(), g2, 0, 0);
            }
        } finally {
            g2.dispose();
        }
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        // Painted outside the look and feel's own path (a plain label, a renderer): a look-and-feel icon still
        // needs its context, which the component's UI can give.
        SynthContext context = null;
        if (base instanceof SynthIcon && c instanceof JComponent) {
            ComponentUI ui = ((JComponent) c).getUI();
            if (ui instanceof SynthUI) {
                context = ((SynthUI) ui).getContext((JComponent) c);
            }
        }
        if (context != null) {
            paintIcon(context, g, x, y, getIconWidth(), getIconHeight());
            return;
        }
        Graphics2D g2 = scaled(g, x, y);
        try {
            base.paintIcon(c, g2, 0, 0);
        } finally {
            g2.dispose();
        }
    }

    private Graphics2D scaled(Graphics g, int x, int y) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.translate(x, y);
        g2.scale(scale, scale);
        return g2;
    }

    @Override
    public int getIconWidth(SynthContext context) {
        int w = base instanceof SynthIcon && context != null ? ((SynthIcon) base).getIconWidth(context) : base.getIconWidth();
        return Math.max(1, (int) Math.round(w * scale));
    }

    @Override
    public int getIconHeight(SynthContext context) {
        int h = base instanceof SynthIcon && context != null ? ((SynthIcon) base).getIconHeight(context) : base.getIconHeight();
        return Math.max(1, (int) Math.round(h * scale));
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
