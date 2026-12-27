package org.atl.fixtures.activitytheme;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.widget.Button;

public final class ThemeActivities {
    public static final class First extends Activity {
        private boolean returningFromSecond;

        @Override
        protected void onCreate(Bundle state) {
            super.onCreate(state);
            checkTheme(this, "FIRST", 24);
            Button open = new Button(this);
            open.setText("Open second activity");
            open.setOnClickListener(view -> {
                returningFromSecond = true;
                startActivity(new Intent(this, Second.class));
            });
            setContentView(open);
        }

        @Override
        protected void onResume() {
            super.onResume();
            if (returningFromSecond) {
                returningFromSecond = false;
                checkTheme(this, "RETURN", 24);
                System.out.println("ATL_ACTIVITY_THEME_RETURN_COMPLETE");
            }
        }
    }

    public static final class Second extends Activity {
        @Override
        protected void onCreate(Bundle state) {
            super.onCreate(state);
            checkTheme(this, "SECOND", 40);
            Button close = new Button(this);
            close.setText("Return to first activity");
            close.setOnClickListener(view -> finish());
            setContentView(close);
        }
    }

    private static void checkTheme(Activity activity, String stage, int expectedWidth) {
        TypedValue value = new TypedValue();
        if (!activity.getTheme().resolveAttribute(R.attr.fixtureWidth, value, true)
                || value.type != TypedValue.TYPE_DIMENSION) {
            throw new AssertionError(stage + " could not resolve fixtureWidth to a dimension: " + value);
        }
        int resolvedWidth = TypedValue.complexToDimensionPixelSize(
                value.data, activity.getResources().getDisplayMetrics());
        if (resolvedWidth != expectedWidth) {
            throw new AssertionError(stage + " resolved width " + resolvedWidth
                    + ", expected " + expectedWidth);
        }
        System.out.println("ATL_ACTIVITY_THEME_" + stage + "_ATTRIBUTE_" + resolvedWidth);

        Drawable drawable = activity.getResources().getDrawable(R.drawable.themed_shape,
                activity.getTheme());
        if (drawable == null || drawable.getIntrinsicWidth() != expectedWidth) {
            throw new AssertionError(stage + " drawable width "
                    + (drawable == null ? "unavailable" : drawable.getIntrinsicWidth())
                    + ", expected " + expectedWidth);
        }
        System.out.println("ATL_ACTIVITY_THEME_" + stage + "_DRAWABLE_" + expectedWidth);
    }
}
