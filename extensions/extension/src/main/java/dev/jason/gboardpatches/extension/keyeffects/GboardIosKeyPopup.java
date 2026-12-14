package dev.jason.gboardpatches.extension.keyeffects;

import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;

/** iOS-style key popup, drawn in the IME window overlay. Only single-character keys pop. */
final class GboardIosKeyPopup {
    private static final long LINGER_MS = 70;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable HIDE = GboardIosKeyPopup::hide;

    private static View overlayHost;
    private static Drawable current;
    private static int pointerId = -1;
    private static float downX;
    private static float downY;

    private GboardIosKeyPopup() {
    }

    static void onTouch(InputMethodService ims, MotionEvent event) {
        if (ims == null || event == null) return;
        try {
            int action = event.getActionMasked();
            int index = event.getActionIndex();
            float x = event.getX(index) + event.getRawX() - event.getX();
            float y = event.getY(index) + event.getRawY() - event.getY();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                pointerId = event.getPointerId(index);
                downX = x;
                downY = y;
                show(ims, x, y);
            } else if (action == MotionEvent.ACTION_CANCEL) {
                hide();
            } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                    && event.getPointerId(index) == pointerId) {
                HANDLER.removeCallbacks(HIDE);
                HANDLER.postDelayed(HIDE, LINGER_MS);
            } else if (action == MotionEvent.ACTION_MOVE) {
                int i = event.findPointerIndex(pointerId);
                if (i < 0) return;
                float mx = event.getX(i) + event.getRawX() - event.getX();
                float my = event.getY(i) + event.getRawY() - event.getY();
                // Glide typing / cursor swipe: get out of the way.
                float limit = ViewConfiguration.get(ims).getScaledTouchSlop() * 3f;
                if (Math.hypot(mx - downX, my - downY) > limit) hide();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void show(InputMethodService ims, float rawX, float rawY) {
        hide();
        if (isPassword(ims.getCurrentInputEditorInfo())) return;
        if (ims.getWindow() == null || ims.getWindow().getWindow() == null) return;
        View decor = ims.getWindow().getWindow().getDecorView();
        View key = findKey(decor, rawX, rawY);
        if (key == null) return;
        TextView label = mainLabel(key);
        if (label == null) return;
        String text = label.getText().toString();
        // Space, Shift, Backspace, Enter, "?123" are not single characters.
        if (text.codePointCount(0, text.length()) != 1 || text.trim().isEmpty()) return;

        int[] keyLoc = new int[2];
        int[] decorLoc = new int[2];
        key.getLocationOnScreen(keyLoc);
        decor.getLocationOnScreen(decorLoc);
        float d = key.getResources().getDisplayMetrics().density;
        RectF cap = new RectF(
                keyLoc[0] - decorLoc[0] + 3 * d,
                keyLoc[1] - decorLoc[1] + 4 * d,
                keyLoc[0] - decorLoc[0] + key.getWidth() - 3 * d,
                keyLoc[1] - decorLoc[1] + key.getHeight() - 4 * d);
        boolean dark = (key.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        Balloon balloon = new Balloon(text, label, cap, decor.getWidth(), d, dark);
        balloon.setBounds(0, 0, decor.getWidth(), decor.getHeight());
        decor.getOverlay().add(balloon);
        overlayHost = decor;
        current = balloon;
        // Long press: let Gboard's own accent chooser show.
        HANDLER.postDelayed(HIDE, ViewConfiguration.getLongPressTimeout());
    }

    private static void hide() {
        HANDLER.removeCallbacks(HIDE);
        if (overlayHost != null && current != null) {
            overlayHost.getOverlay().remove(current);
        }
        overlayHost = null;
        current = null;
    }

    private static boolean isPassword(EditorInfo info) {
        if (info == null) return false;
        int type = info.inputType & InputType.TYPE_MASK_CLASS;
        int variation = info.inputType & InputType.TYPE_MASK_VARIATION;
        if (type == InputType.TYPE_CLASS_NUMBER) {
            return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        }
        return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
    }

    private static View findKey(View view, float x, float y) {
        if (view == null || view.getVisibility() != View.VISIBLE) return null;
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        if (x < loc[0] || y < loc[1]
                || x >= loc[0] + view.getWidth() || y >= loc[1] + view.getHeight()) {
            return null;
        }
        if (view.getClass().getSimpleName().contains("SoftKeyView")) return view;
        if (view instanceof ViewGroup group) {
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View match = findKey(group.getChildAt(i), x, y);
                if (match != null) return match;
            }
        }
        return null;
    }

    /** Largest visible text in the key (ignores the small secondary hints). */
    private static TextView mainLabel(View view) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof TextView text) {
            return text.length() > 0 ? text : null;
        }
        TextView best = null;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = mainLabel(group.getChildAt(i));
                if (found != null && (best == null || found.getTextSize() > best.getTextSize())) {
                    best = found;
                }
            }
        }
        return best;
    }

    private static final class Balloon extends Drawable {
        private final String text;
        private final Path path = new Path();
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float textX;
        private final float textY;

        Balloon(String text, TextView label, RectF cap, int maxWidth, float d, boolean dark) {
            this.text = text;
            float grow = cap.width() * 0.38f;
            float width = cap.width() + 2 * grow;
            float left = Math.max(d, Math.min(cap.left - grow, maxWidth - width - d));
            float right = left + width;
            float headBottom = cap.top - cap.height() * 0.2f;
            float top = Math.max(d, headBottom - cap.height() * 1.15f);
            float neck = cap.top + cap.height() * 0.15f;
            float r = 10 * d;
            float rk = 6 * d;

            path.moveTo(left + r, top);
            path.lineTo(right - r, top);
            path.quadTo(right, top, right, top + r);
            path.lineTo(right, headBottom - r);
            path.cubicTo(right, headBottom, cap.right, headBottom, cap.right, neck);
            path.lineTo(cap.right, cap.bottom - rk);
            path.quadTo(cap.right, cap.bottom, cap.right - rk, cap.bottom);
            path.lineTo(cap.left + rk, cap.bottom);
            path.quadTo(cap.left, cap.bottom, cap.left, cap.bottom - rk);
            path.lineTo(cap.left, neck);
            path.cubicTo(cap.left, headBottom, left, headBottom, left, headBottom - r);
            path.lineTo(left, top + r);
            path.quadTo(left, top, left + r, top);
            path.close();

            fill.setColor(dark ? 0xFF6B6B6E : 0xFFFFFFFF);
            fill.setShadowLayer(8 * d, 0, 2 * d, 0x55000000);
            ink.setColor(dark ? 0xFFFFFFFF : 0xFF000000);
            ink.setTypeface(label.getTypeface());
            ink.setTextSize(label.getTextSize() * 1.7f);
            ink.setTextAlign(Paint.Align.CENTER);
            textX = (left + right) / 2;
            textY = (top + headBottom) / 2 - (ink.ascent() + ink.descent()) / 2;
        }

        @Override
        public void draw(Canvas canvas) {
            canvas.drawPath(path, fill);
            canvas.drawText(text, textX, textY, ink);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
