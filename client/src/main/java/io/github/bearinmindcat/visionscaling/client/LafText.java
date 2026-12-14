package io.github.bearinmindcat.visionscaling.client;

import java.awt.Window;
import javax.swing.UIManager;

/**
 * Text drawn at the size Vision gives it.
 *
 * <p>Ignition's look and feel (Synthetica) draws a Vision component's text at its font size times the Windows DPI
 * / 96 whenever Java itself doesn't scale the screen, i.e. its UI scale was 1 or less when the client started
 * ({@code StyleWrapper.getFont} → {@code SyntheticaLookAndFeel.scaleFontSize}, on for components whose
 * {@code Synthetica.font.enabled.<name>} Vision sets to false). A client started in a Remote Desktop session at
 * 100 % (a phone) on a server whose Windows reports 120 DPI drew every label, button and value 25 % bigger than
 * Vision laid it out: names ran past their boxes, buttons ended in "...", and the text no longer matched the
 * Designer. Vision never makes the boxes bigger to match.
 *
 * <p>Telling Synthetica not to follow the system DPI ({@code Synthetica.font.respectSystemDPI} = false) draws the
 * text at Vision's size. Where Java scales the screen itself (the usual case) that is already Synthetica's default,
 * so nothing changes there. The look and feel's own default fonts were scaled once at startup and keep their size.
 */
final class LafText {

    static final String KEY = "Synthetica.font.respectSystemDPI";
    private static boolean applied;
    private static Object before;

    private LafText() {
    }

    /** Turns Synthetica's DPI text scaling off (on = true) or gives it back; redraws the client when it changes. */
    static void apply(boolean on) {
        if (on == applied) {
            return;
        }
        if (on) {
            before = UIManager.get(KEY);
            UIManager.put(KEY, Boolean.FALSE);
            Debug.log("look and feel DPI text scaling off (was %s)", before);
        } else {
            UIManager.put(KEY, before);
            Debug.log("look and feel DPI text scaling back to %s", before);
            before = null;
        }
        applied = on;
        for (Window w : Window.getWindows()) {
            if (w.isDisplayable()) {
                w.invalidate();
                w.validate();
                w.repaint();
            }
        }
    }
}
