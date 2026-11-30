package dev.phonemic;

import android.graphics.Insets;
import android.view.View;
import android.view.WindowInsets;

/**
 * Android 15+ draws apps edge to edge (behind the status and navigation bars)
 * and apps targeting 35+ cannot opt out. This pads the screen by the system-bar,
 * cutout and keyboard insets so nothing is hidden behind them. Call only on
 * API 30+; older versions keep the classic window and need nothing.
 */
final class EdgeToEdge {
    private EdgeToEdge() {
    }

    static void apply(View view) {
        view.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            }
        });
    }
}
