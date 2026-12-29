package com.xfw.webview.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.DigitsKeyListener;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.xfw.webview.R;
import com.xfw.webview.util.XfwToast;

/**
 * 设置页数值行：说明文字 + 主题滑杆 + 自定义数值输入框。
 * 两者双向同步：拖滑杆实时改输入框并保存；输入合法自定义值立即移动滑杆；
 * 失焦或按完成时把超出范围的值夹回 [min,max] 并提示。
 */
public class NumberSettingView extends LinearLayout {

    public interface OnValueChangedListener {
        void onValueChanged(int value);
    }

    private final TextView tvTitle;
    private final TextView tvDesc;
    private final XfwSlider slider;
    private final EditText edit;
    private final TextView tvUnit;

    private int min = 0;
    private int max = 100;
    private int current = 0;
    private String unit = "";
    private boolean updating = false;
    private OnValueChangedListener listener;

    public NumberSettingView(Context context) {
        this(context, null);
    }

    public NumberSettingView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        setPadding(0, Math.round(10 * d), 0, Math.round(3 * d));

        tvTitle = new TextView(context);
        tvTitle.setTextColor(0xFFE7E9EA);
        tvTitle.setTextSize(15f);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        addView(tvTitle, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        tvDesc = new TextView(context);
        tvDesc.setTextColor(0xFF71767B);
        tvDesc.setTextSize(12f);
        tvDesc.setLineSpacing(Math.round(1.5f * d), 1f);
        LayoutParams dlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        dlp.topMargin = Math.round(2 * d);
        addView(tvDesc, dlp);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams rlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Math.round(1 * d);
        addView(row, rlp);

        slider = new XfwSlider(context);
        LayoutParams slp = new LayoutParams(0, Math.round(46 * d), 1f);
        row.addView(slider, slp);

        edit = new EditText(context);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_NUMBER);
        edit.setFilters(new InputFilter[]{
                new InputFilter.LengthFilter(6),
                DigitsKeyListener.getInstance("0123456789")
        });
        edit.setTextColor(0xFFE7E9EA);
        edit.setTextSize(14f);
        edit.setGravity(Gravity.CENTER);
        edit.setSelectAllOnFocus(true);
        edit.setBackgroundResource(R.drawable.bg_pill_input);
        edit.setPadding(Math.round(6 * d), 0, Math.round(6 * d), 0);
        LayoutParams elp = new LayoutParams(Math.round(64 * d), Math.round(38 * d));
        elp.leftMargin = Math.round(8 * d);
        row.addView(edit, elp);

        tvUnit = new TextView(context);
        tvUnit.setTextColor(0xFF71767B);
        tvUnit.setTextSize(12f);
        tvUnit.setGravity(Gravity.CENTER_VERTICAL);
        tvUnit.setMinWidth(Math.round(24 * d));
        LayoutParams ulp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        ulp.leftMargin = Math.round(5 * d);
        row.addView(tvUnit, ulp);

        slider.setOnValueChangeListener(v -> {
            if (updating) return;
            if (v == current) return;
            current = v;
            setEditText(v);
            if (listener != null) listener.onValueChanged(v);
        });

        edit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (updating) return;
                String raw = s == null ? "" : s.toString().trim();
                if (raw.isEmpty()) return;
                int v;
                try { v = Integer.parseInt(raw); } catch (Throwable t) { return; }
                if (v < min || v > max) return; // 等失焦/完成时再夹回，避免输入中途被抢改
                if (v == current) return;
                current = v;
                updating = true;
                slider.setValue(v);
                updating = false;
                if (listener != null) listener.onValueChanged(v);
            }
        });

        edit.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) commitText();
        });
        edit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_NEXT) {
                commitText();
                edit.clearFocus();
                InputMethodManager imm = (InputMethodManager) getContext()
                        .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(edit.getWindowToken(), 0);
                return true;
            }
            return false;
        });
    }

    /** 绑定标题、说明、单位、范围与初始值；不会触发回调。 */
    public void bind(String title, String desc, String unit, int min, int max,
                     int initial, OnValueChangedListener listener) {
        this.min = min;
        this.max = Math.max(min + 1, max);
        this.unit = unit == null ? "" : unit;
        this.current = clamp(initial, this.min, this.max);
        this.listener = listener;
        tvTitle.setText(title);
        StringBuilder sb = new StringBuilder();
        if (desc != null && !desc.isEmpty()) sb.append(desc).append('\n');
        sb.append("范围 ").append(this.min).append('–').append(this.max);
        if (!this.unit.isEmpty()) sb.append(' ').append(this.unit);
        tvDesc.setText(sb.toString());
        tvUnit.setText(this.unit);
        updating = true;
        slider.setRange(this.min, this.max, this.current);
        setEditText(this.current);
        updating = false;
        setContentDescription(title + "，当前 " + this.current
                + (this.unit.isEmpty() ? "" : this.unit) + "，可拖动滑杆或直接输入数值");
    }

    public int getValue() { return current; }

    /** 供联动约束或外部重置时同步显示，不触发回调。 */
    public void setValueFromOutside(int v) {
        int nv = clamp(v, min, max);
        if (nv == current) {
            if (!String.valueOf(nv).equals(edit.getText().toString())) {
                updating = true;
                setEditText(nv);
                updating = false;
            }
            return;
        }
        current = nv;
        updating = true;
        slider.setValue(nv);
        setEditText(nv);
        updating = false;
        setContentDescription(tvTitle.getText() + "，当前 " + nv
                + (unit == null || unit.isEmpty() ? "" : unit));
    }

    /** 把输入框里尚未提交的值结算一次。 */
    public void commitNow() {
        commitText();
    }

    public void setControlsEnabled(boolean enabled) {
        if (!enabled && edit.hasFocus()) commitText();
        slider.setEnabled(enabled);
        edit.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.45f);
    }

    private void setEditText(int v) {
        String s = String.valueOf(v);
        if (!s.equals(edit.getText().toString())) {
            edit.setText(s);
            edit.setSelection(edit.getText().length());
        }
    }

    private void commitText() {
        String raw = edit.getText() == null ? "" : edit.getText().toString().trim();
        int parsed = -1;
        if (!raw.isEmpty()) {
            try { parsed = Integer.parseInt(raw); } catch (Throwable ignored) {}
        }
        boolean clamped = false;
        int target;
        if (parsed < 0) {
            target = current;
        } else {
            target = clamp(parsed, min, max);
            clamped = target != parsed;
        }
        boolean changed = target != current;
        current = target;
        updating = true;
        slider.setValue(target);
        setEditText(target);
        updating = false;
        if (changed && listener != null) listener.onValueChanged(target);
        if (clamped) {
            XfwToast.show(getContext(), "已调整到允许范围 " + min + "–" + max
                    + (unit == null || unit.isEmpty() ? "" : " " + unit));
        }
        setContentDescription(tvTitle.getText() + "，当前 " + target
                + (unit == null || unit.isEmpty() ? "" : unit));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}