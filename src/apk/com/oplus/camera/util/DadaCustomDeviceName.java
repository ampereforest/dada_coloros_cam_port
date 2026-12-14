package com.oplus.camera.util;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Sprint 20 Section 7: Dynamic "Custom device names" watermark setting for OplusCamera on Xiaomi 15 (dada).
 *
 * - Injects a native COUIJumpPreference ("Custom device names") directly above "About Camera"
 *   inside the exact same grouped card in OplusCamera > Settings > General.
 * - Opens a native ColorOS 17 Dark Mode COUIAlertDialog (com.coui.appcompat.dialog.a) with a
 *   COUI-styled text input field, Cancel / Reset / Save actions.
 * - Stores user's custom string cleanly in SharedPreferences (empty/unset -> defaults to "Xiaomi 15",
 *   ZERO hardcoded custom test names).
 * - Dynamically feeds MarketNameInfo (Ldt/d), WatermarkProcessParameter (Lzs/g.A/B), and DadaJpegSaver
 *   so ALL native watermark styles (Hasselblad, LUMO, Brand power, Text, Classic, Film, etc.) update live.
 */
public final class DadaCustomDeviceName {
    private static final String TAG = "DadaCustomDeviceName";
    private static final String PREF_FILE = "dada_custom_watermark";
    private static final String KEY_CUSTOM_NAME = "custom_device_name";
    private static final String PREF_ROW_KEY = "pref_dada_custom_device_name";
    private static final String DEFAULT_DEVICE_NAME = "Xiaomi 15";
    private static final int MAX_NAME_LEN = 40;

    private static volatile String sCachedCustomName = null;

    private DadaCustomDeviceName() {}

    private static Context getAppContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {}
        return null;
    }

    /** Returns trimmed user custom name, or "" when default ("Xiaomi 15") is active. */
    public static String getCustomName(Context ctx) {
        String cached = sCachedCustomName;
        if (cached != null) return cached;
        Context useCtx = (ctx != null) ? ctx.getApplicationContext() : getAppContext();
        if (useCtx == null) useCtx = ctx;
        if (useCtx != null) {
            try {
                SharedPreferences sp = useCtx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
                String val = sp.getString(KEY_CUSTOM_NAME, "");
                if (val == null) val = "";
                val = val.trim();
                sCachedCustomName = val;
                return val;
            } catch (Throwable t) {
                Log.w(TAG, "getCustomName err: " + t);
            }
        }
        return "";
    }

    /** Returns active custom name if set, otherwise "Xiaomi 15". */
    public static String getEffectiveDeviceName(Context ctx) {
        String custom = getCustomName(ctx);
        return (custom != null && !custom.isEmpty()) ? custom : DEFAULT_DEVICE_NAME;
    }

    /** Persists trimmed custom name (empty -> reset to default "Xiaomi 15") and syncs Ldt/d caches. */
    public static void setCustomName(Context ctx, String rawName) {
        String cleaned = (rawName != null) ? rawName.trim() : "";
        if (cleaned.length() > MAX_NAME_LEN) {
            cleaned = cleaned.substring(0, MAX_NAME_LEN).trim();
        }
        sCachedCustomName = cleaned;
        Context useCtx = (ctx != null) ? ctx.getApplicationContext() : getAppContext();
        if (useCtx == null) useCtx = ctx;
        if (useCtx != null) {
            try {
                useCtx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_CUSTOM_NAME, cleaned)
                        .commit();
            } catch (Throwable t) {
                Log.w(TAG, "setCustomName pref err: " + t);
            }
        }
        syncMarketNameCache(useCtx);
        Log.i(TAG, "setCustomName -> '" + (cleaned.isEmpty() ? "<default:" + DEFAULT_DEVICE_NAME + ">" : cleaned) + "'");
    }

    /** Hooked into Ldt/d (MarketNameInfo) a/b/c/d/e: returns custom name if set, else Xiaomi 15 (normalizing PLZ110). */
    public static String resolveMarketName(String stockVal) {
        String custom = getCustomName(null);
        if (custom != null && !custom.isEmpty()) {
            return custom;
        }
        if (stockVal != null && !stockVal.isEmpty() && !"PLZ110".equalsIgnoreCase(stockVal.trim())) {
            return stockVal;
        }
        return DEFAULT_DEVICE_NAME;
    }

    /** Hooked into WatermarkProcessParameter.covertToWatermarkYuvInfo: injects custom name into Lzs/g.A & B. */
    public static void applyToYuvInfo(Object yuvInfo) {
        if (yuvInfo == null) return;
        try {
            String eff = getEffectiveDeviceName(null);
            Class<?> cls = yuvInfo.getClass();
            String custom = getCustomName(null);
            if (custom != null && !custom.isEmpty()) {
                cls.getField("A").set(yuvInfo, custom);
                cls.getField("B").set(yuvInfo, custom);
            } else {
                Object curA = cls.getField("A").get(yuvInfo);
                Object curB = cls.getField("B").get(yuvInfo);
                if (!(curA instanceof String) || ((String) curA).isEmpty()) {
                    cls.getField("A").set(yuvInfo, eff);
                }
                if (!(curB instanceof String) || ((String) curB).isEmpty()) {
                    cls.getField("B").set(yuvInfo, eff);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "applyToYuvInfo err: " + t);
        }
    }

    /** Returns true if preference key belongs to DadaCustomDeviceName so CSAF.Y() never strips it. */
    public static boolean isProtectedSettingKey(String key) {
        return PREF_ROW_KEY.equals(key);
    }

    /** Updates Ldt/d static caches (a, b, c) immediately so live watermark preview & capture reflect changes. */
    public static void syncMarketNameCache(Context ctx) {
        try {
            String custom = getCustomName(ctx);
            Class<?> dCls = Class.forName("dt.d");
            if (custom != null && !custom.isEmpty()) {
                setStaticStringField(dCls, "a", custom);
                setStaticStringField(dCls, "b", custom);
                setStaticStringField(dCls, "c", custom);
            } else {
                setStaticStringField(dCls, "b", null);
                setStaticStringField(dCls, "c", null);
                // Re-resolve stock market name cleanly
                String stock = DEFAULT_DEVICE_NAME;
                try {
                    Object res = dCls.getMethod("b").invoke(null);
                    if (res instanceof String && !((String) res).isEmpty()) {
                        stock = (String) res;
                    }
                } catch (Throwable ignored) {}
                setStaticStringField(dCls, "a", stock);
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncMarketNameCache err: " + t);
        }
    }

    private static void setStaticStringField(Class<?> cls, String name, String val) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.set(null, val);
        } catch (Throwable ignored) {}
    }

    /**
     * Hooked into CameraSettingActivityFragment right after M1 ("pref_about_key") is initialized.
     * Inserts a native COUIJumpPreference ("Custom device names") directly above "About Camera"
     * inside the exact same PreferenceGroup card.
     */
    public static void injectSettingsRow(final Object fragment, final Object aboutPref) {
        if (aboutPref == null) return;
        try {
            ClassLoader cl = aboutPref.getClass().getClassLoader();
            Class<?> prefCls = Class.forName("androidx.preference.Preference", false, cl);
            Class<?> groupCls = Class.forName("androidx.preference.PreferenceGroup", false, cl);
            Class<?> jumpCls = Class.forName("com.coui.appcompat.preference.COUIJumpPreference", false, cl);
            Class<?> couiPrefCls = Class.forName("com.coui.appcompat.preference.COUIPreference", false, cl);
            Class<?> clickIfc = Class.forName("androidx.preference.Preference$d", false, cl);

            // Resolve parent PreferenceGroup (Preference.B0)
            Field parentField = prefCls.getField("B0");
            Object parentGroup = parentField.get(aboutPref);
            if (parentGroup == null || !groupCls.isInstance(parentGroup)) {
                Log.w(TAG, "injectSettingsRow: aboutPref parentGroup is null");
                return;
            }

            // Context from Preference.a (or fragment.getContext())
            Context prefCtx = null;
            try {
                Field ctxField = prefCls.getField("a");
                Object c = ctxField.get(aboutPref);
                if (c instanceof Context) prefCtx = (Context) c;
            } catch (Throwable ignored) {}
            if (prefCtx == null && fragment != null) {
                try {
                    Object c = fragment.getClass().getMethod("getContext").invoke(fragment);
                    if (c instanceof Context) prefCtx = (Context) c;
                } catch (Throwable ignored) {}
            }
            if (prefCtx == null) return;
            final Context uiCtx = prefCtx;

            // Keep Ldt/d synced on settings entry
            syncMarketNameCache(uiCtx);

            // Idempotent check: reuse existing row if already injected
            Method findPref = groupCls.getMethod("j0", CharSequence.class);
            Object existing = findPref.invoke(parentGroup, PREF_ROW_KEY);
            if (existing != null) {
                updateRowAssignment(couiPrefCls, existing, getCustomName(uiCtx));
                return;
            }

            // Re-space sibling orders (0, 10, 20, ...) so Custom device names sits STRICTLY right above About Camera
            Field orderField = prefCls.getField("g");
            Method getCount = groupCls.getMethod("l0");
            Method getChild = groupCls.getMethod("k0", int.class);
            int count = ((Integer) getCount.invoke(parentGroup)).intValue();
            int aboutOrder = 10;
            for (int i = 0; i < count; i++) {
                Object child = getChild.invoke(parentGroup, Integer.valueOf(i));
                if (child == null) continue;
                int ord = (i + 1) * 10;
                orderField.setInt(child, ord);
                if (child == aboutPref) {
                    aboutOrder = ord;
                }
            }

            // Instantiate native COUIJumpPreference matching About Camera 1:1
            Constructor<?> jumpCtor = jumpCls.getConstructor(Context.class);
            final Object customPref = jumpCtor.newInstance(uiCtx);

            // Set key, title, order (directly above About Camera), non-persistent, no icon space
            prefCls.getMethod("Y", String.class).invoke(customPref, PREF_ROW_KEY);
            prefCls.getMethod("c0", CharSequence.class).invoke(customPref, "Custom device names");
            orderField.setInt(customPref, aboutOrder - 5);
            try {
                Field persistField = prefCls.getField("x");
                persistField.setBoolean(customPref, false);
            } catch (Throwable ignored) {}

            updateRowAssignment(couiPrefCls, customPref, getCustomName(uiCtx));

            // Wire click listener (Preference.f -> Preference$d.h(Preference)Z)
            Object clickProxy = Proxy.newProxyInstance(cl, new Class<?>[]{clickIfc}, new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if ("h".equals(method.getName())) {
                        showCustomDeviceNameDialog(uiCtx, couiPrefCls, customPref);
                        return Boolean.TRUE;
                    }
                    return null;
                }
            });
            prefCls.getField("f").set(customPref, clickProxy);

            // Add into the EXACT same PreferenceGroup card as About Camera
            groupCls.getMethod("i0", prefCls).invoke(parentGroup, customPref);
            Log.i(TAG, "injectSettingsRow: injected 'Custom device names' at order=" + (aboutOrder - 5)
                    + " directly above 'About Camera' (order=" + aboutOrder + ") in same card");
        } catch (Throwable t) {
            Log.e(TAG, "injectSettingsRow failed: " + t, t);
        }
    }

    private static void updateRowAssignment(Class<?> couiPrefCls, Object pref, String customName) {
        if (pref == null || couiPrefCls == null) return;
        try {
            Method setAssign = couiPrefCls.getMethod("i0", CharSequence.class);
            setAssign.invoke(pref, (customName != null && !customName.isEmpty()) ? customName : "");
        } catch (Throwable ignored) {}
    }

    private static int dp(Context ctx, float dpVal) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dpVal, ctx.getResources().getDisplayMetrics()));
    }

    /**
     * Opens an authentic ColorOS 17 Dark Mode COUI input dialog (native com.coui.appcompat.dialog.a)
     * styled after COUI 17 SingleEdit / suqi8/coui InputDialogLayout & DialogButtonBar.
     */
    private static void showCustomDeviceNameDialog(
            final Context ctx, final Class<?> couiPrefCls, final Object rowPref) {
        try {
            final String curCustom = getCustomName(ctx);

            // Outer container matching COUI 17 InputDialogLayout (24dp horizontal margin, clean dark spacing)
            LinearLayout root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(ctx, 24), dp(ctx, 8), dp(ctx, 24), dp(ctx, 12));

            // COUI Dark Mode rounded input pill box (#262628 surface + subtle 1dp #2EFFFFFF hairline border)
            final FrameLayout inputWrap = new FrameLayout(ctx);
            final GradientDrawable boxBg = new GradientDrawable();
            boxBg.setColor(0xFF262628);
            boxBg.setCornerRadius(dp(ctx, 14));
            boxBg.setStroke(dp(ctx, 1), 0x33FFFFFF);
            inputWrap.setBackground(boxBg);
            LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            root.addView(inputWrap, wrapLp);

            final EditText edit = new EditText(ctx);
            edit.setBackground(null);
            edit.setTextColor(0xF2FFFFFF);
            edit.setHintTextColor(0x66FFFFFF);
            edit.setHint(DEFAULT_DEVICE_NAME);
            edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            edit.setSingleLine(true);
            edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
            edit.setImeOptions(EditorInfo.IME_ACTION_DONE);
            edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_NAME_LEN)});
            edit.setPadding(dp(ctx, 16), dp(ctx, 13), dp(ctx, 44), dp(ctx, 13));
            edit.setMinHeight(dp(ctx, 48));
            if (curCustom != null && !curCustom.isEmpty()) {
                edit.setText(curCustom);
                edit.setSelection(curCustom.length());
            }
            FrameLayout.LayoutParams editLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            inputWrap.addView(edit, editLp);

            // Subtle COUI quick-clear button inside right end of input field
            final TextView clearBtn = new TextView(ctx);
            clearBtn.setText("\u00D7");
            clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            clearBtn.setTextColor(0x99FFFFFF);
            clearBtn.setGravity(Gravity.CENTER);
            GradientDrawable clearBg = new GradientDrawable();
            clearBg.setShape(GradientDrawable.OVAL);
            clearBg.setColor(0x26FFFFFF);
            clearBtn.setBackground(clearBg);
            int cbSz = dp(ctx, 22);
            FrameLayout.LayoutParams cbLp = new FrameLayout.LayoutParams(cbSz, cbSz);
            cbLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            cbLp.rightMargin = dp(ctx, 12);
            clearBtn.setVisibility((curCustom != null && !curCustom.isEmpty()) ? View.VISIBLE : View.GONE);
            clearBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    edit.setText("");
                }
            });
            inputWrap.addView(clearBtn, cbLp);

            // Helper caption + live character counter row (COUI SingleInput pattern)
            LinearLayout metaRow = new LinearLayout(ctx);
            metaRow.setOrientation(LinearLayout.HORIZONTAL);
            metaRow.setPadding(dp(ctx, 4), dp(ctx, 8), dp(ctx, 4), 0);
            TextView helperTv = new TextView(ctx);
            helperTv.setText("Leave empty to use default (" + DEFAULT_DEVICE_NAME + ")");
            helperTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            helperTv.setTextColor(0x80FFFFFF);
            LinearLayout.LayoutParams helperLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            metaRow.addView(helperTv, helperLp);

            final TextView countTv = new TextView(ctx);
            countTv.setText((curCustom != null ? curCustom.length() : 0) + "/" + MAX_NAME_LEN);
            countTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            countTv.setTextColor(0x80FFFFFF);
            metaRow.addView(countTv);
            root.addView(metaRow);

            edit.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    boxBg.setStroke(dp(ctx, hasFocus ? 1.5f : 1f), hasFocus ? 0xCC1A8CFF : 0x33FFFFFF);
                }
            });
            edit.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
                @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
                @Override
                public void afterTextChanged(Editable s) {
                    int len = (s != null) ? s.length() : 0;
                    clearBtn.setVisibility(len > 0 ? View.VISIBLE : View.GONE);
                    countTv.setText(len + "/" + MAX_NAME_LEN);
                }
            });

            // Build native ColorOS 17 COUIAlertDialog (com.coui.appcompat.dialog.a)
            ClassLoader cl = ctx.getClassLoader();
            Class<?> dlgBuilderCls = Class.forName("com.coui.appcompat.dialog.a", false, cl);
            Object builder = dlgBuilderCls.getConstructor(Context.class).newInstance(ctx);
            dlgBuilderCls.getMethod("x", CharSequence.class).invoke(builder, "Custom device names");
            dlgBuilderCls.getMethod("setView", View.class).invoke(builder, root);

            // Positive button: "Save" (recommended COUI primary capsule via u(String, listener, true))
            DialogInterface.OnClickListener saveClick = new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    String entered = (edit.getText() != null) ? edit.getText().toString() : "";
                    setCustomName(ctx, entered);
                    updateRowAssignment(couiPrefCls, rowPref, getCustomName(ctx));
                }
            };
            try {
                dlgBuilderCls.getMethod("u", String.class, DialogInterface.OnClickListener.class, boolean.class)
                        .invoke(builder, "Save", saveClick, Boolean.TRUE);
            } catch (Throwable ignored) {
                dlgBuilderCls.getMethod("t", CharSequence.class, DialogInterface.OnClickListener.class)
                        .invoke(builder, "Save", saveClick);
            }

            // Neutral button: "Reset" (restores default Xiaomi 15)
            DialogInterface.OnClickListener resetClick = new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    setCustomName(ctx, "");
                    updateRowAssignment(couiPrefCls, rowPref, "");
                }
            };
            dlgBuilderCls.getMethod("q", CharSequence.class, DialogInterface.OnClickListener.class)
                    .invoke(builder, "Reset", resetClick);

            // Negative button: "Cancel"
            DialogInterface.OnClickListener cancelClick = new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    if (d != null) d.dismiss();
                }
            };
            dlgBuilderCls.getMethod("n", CharSequence.class, DialogInterface.OnClickListener.class)
                    .invoke(builder, "Cancel", cancelClick);

            Object dialog = dlgBuilderCls.getMethod("show").invoke(builder);
            if (dialog instanceof android.app.Dialog) {
                android.view.Window w = ((android.app.Dialog) dialog).getWindow();
                if (w != null) {
                    w.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
                    w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
                }
            }
            edit.requestFocus();
            Log.i(TAG, "showCustomDeviceNameDialog: opened native COUI dialog (cur='" + curCustom + "')");
        } catch (Throwable t) {
            Log.e(TAG, "showCustomDeviceNameDialog failed: " + t, t);
        }
    }
}
