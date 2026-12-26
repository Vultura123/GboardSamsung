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

import java.text.BreakIterator;

/** iOS-style key popup for letters, digits, symbols and emoji, drawn in the IME window overlay. */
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
        // Space, Shift, Backspace, Enter, "?123" have no single-character label.
        // Emoji drawn by a custom view have no text, so the view itself is copied into the balloon.
        View emoji = findEmojiView(key);
        String letter = emoji == null ? describedLetter(key) : null;
        TextView label = emoji == null ? singleCharLabel(key, letter) : null;
        String text = label != null ? clean(label.getText()) : letter;
        if (text == null && emoji == null) return;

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

        Balloon balloon = new Balloon(text, label, emoji, cap, decor.getWidth(), d, dark);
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
        // Emoji grid cells are not SoftKeyViews.
        if (isEmojiView(view) || isEmojiText(view)) return view;
        if (view instanceof ViewGroup group) {
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View match = findKey(group.getChildAt(i), x, y);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static boolean isEmojiView(View view) {
        return !(view instanceof ViewGroup) && !(view instanceof TextView)
                && view.getClass().getSimpleName().contains("Emoji");
    }

    private static boolean isEmojiText(View view) {
        if (!(view instanceof TextView tv)) return false;
        String text = clean(tv.getText());
        if (!isSingleSymbol(text)) return false;
        int first = text.codePointAt(0);
        return first >= 0x2000 && Character.getType(first) == Character.OTHER_SYMBOL;
    }

    private static View findEmojiView(View view) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (isEmojiView(view)) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findEmojiView(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    /** One character as seen on screen; an emoji can be made of several code points. */
    private static boolean isSingleSymbol(String text) {
        if (text == null) return false;
        BreakIterator it = BreakIterator.getCharacterInstance();
        it.setText(text);
        it.first();
        // Older Android splits joined emoji, so a zero-width joiner also counts as one.
        return it.next() == text.length()
                || (text.indexOf('\u200D') >= 0 && text.length() <= 16);
    }

    /** Letter from the accessibility text ("q" or "q, 1"), for keys without a readable label. */
    private static String describedLetter(View key) {
        String desc = clean(key.getContentDescription());
        if (desc == null || !Character.isLetter(desc.charAt(0))) return null;
        if (desc.length() == 1 || desc.charAt(1) == ',' || desc.charAt(1) == ' ') {
            return desc.substring(0, 1);
        }
        return null;
    }

    private static String clean(CharSequence raw) {
        if (raw == null) return null;
        String text = raw.toString().replaceAll("[\\u200B\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]", "").trim();
        return text.isEmpty() ? null : text;
    }

    /**
     * Largest visible single-character text. When the wanted letter is known, only that letter
     * counts, so a small secondary hint is never shown in its place.
     */
    private static TextView singleCharLabel(View view, String wanted) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof TextView tv) {
            String text = clean(tv.getText());
            if (!isSingleSymbol(text)) return null;
            return wanted == null || text.equalsIgnoreCase(wanted) ? tv : null;
        }
        TextView best = null;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = singleCharLabel(group.getChildAt(i), wanted);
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

        private final View emoji;
        private final float headY;
        private final float emojiScale;

        Balloon(String text, TextView label, View emoji, RectF cap, int maxWidth, float d, boolean dark) {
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
            if (label != null) ink.setTypeface(label.getTypeface());
            ink.setTextSize(label != null ? label.getTextSize() * 1.7f : cap.height() * 0.75f);
            ink.setTextAlign(Paint.Align.CENTER);
            textX = (left + right) / 2;
            textY = (top + headBottom) / 2 - (ink.ascent() + ink.descent()) / 2;
            this.emoji = emoji;
            headY = (top + headBottom) / 2;
            emojiScale = emoji == null ? 1f : Math.min(1.7f, Math.min(
                    width / Math.max(1, emoji.getWidth()),
                    (headBottom - top) / Math.max(1, emoji.getHeight())));
        }

        @Override
        public void draw(Canvas canvas) {
            canvas.drawPath(path, fill);
            if (emoji == null) {
                canvas.drawText(text, textX, textY, ink);
                return;
            }
            int save = canvas.save();
            canvas.translate(textX - emoji.getWidth() * emojiScale / 2,
                    headY - emoji.getHeight() * emojiScale / 2);
            canvas.scale(emojiScale, emojiScale);
            emoji.draw(canvas);
            canvas.restoreToCount(save);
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
