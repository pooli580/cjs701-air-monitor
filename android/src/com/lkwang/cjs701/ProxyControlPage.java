package com.lkwang.cjs701;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Date;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLException;

final class ProxyControlPage extends ScrollView {
    private static final String PAIRING = "md1000_proxy_pairing";
    private final Activity activity;
    private final SharedPreferences settings;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final TextView endpoint;
    private final TextView summary;
    private final TextView remoteNode;
    private final TextView downloadNode;
    private final TextView deviceInfo;
    private final TextView speedInfo;
    private final QuotaRow subscriptionA;
    private final QuotaRow subscriptionB;
    private final Button pair;
    private final Button refresh;
    private final Button speedDetails;
    private final Button allowDevice;
    private final Button remoteMode;
    private final Button downloadMode;
    private JSONObject report;
    private boolean active;
    private boolean busy;
    private int generation;
    private final Runnable followUp = () -> query(null);

    ProxyControlPage(Activity context, SharedPreferences settings) {
        super(context);
        activity = context;
        this.settings = settings;
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        LinearLayout page = column();
        page.setPadding(dp(20), dp(18), dp(20), dp(20));
        addView(page);

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("代理", 30, AppUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        pair = button("配对", false);
        pair.setOnClickListener(view -> pairDevice());
        header.addView(pair, new LinearLayout.LayoutParams(dp(72), dp(48)));
        page.addView(header);
        endpoint = text("MD1000 · 局域网", 13, AppUi.MUTED);
        page.addView(endpoint);

        LinearLayout device = card(page, "本机接入");
        deviceInfo = text("等待配对", 15, AppUi.INK);
        device.addView(deviceInfo);
        summary = text("", 14, AppUi.MUTED);
        append(device, summary, 4);
        allowDevice = button("启用本机接入", true);
        allowDevice.setOnClickListener(view -> toggleDevice());
        append(device, allowDevice, 8);
        LinearLayout modes = new LinearLayout(activity);
        remoteMode = button("远程模式", false);
        remoteMode.setOnClickListener(view -> action("mode", "remote"));
        downloadMode = button("下载模式", false);
        downloadMode.setOnClickListener(view -> action("mode", "download"));
        LinearLayout.LayoutParams firstMode = new LinearLayout.LayoutParams(0, -2, 1);
        firstMode.setMarginEnd(dp(8));
        modes.addView(remoteMode, firstMode);
        modes.addView(downloadMode, new LinearLayout.LayoutParams(0, -2, 1));
        append(device, modes, 6);

        LinearLayout quota = card(page, "订阅剩余流量");
        subscriptionA = new QuotaRow(quota, "订阅 A", 8);
        subscriptionB = new QuotaRow(quota, "订阅 B", 14);

        LinearLayout remote = card(page, "远程线路");
        remoteNode = text("—", 15, AppUi.MUTED);
        remote.addView(remoteNode);

        LinearLayout download = card(page, "下载线路");
        downloadNode = text("—", 15, AppUi.MUTED);
        download.addView(downloadNode);
        speedInfo = text("等待第一次自动测速", 14, AppUi.MUTED);
        speedInfo.setPadding(0, dp(8), 0, 0);
        download.addView(speedInfo);
        speedDetails = button("查看测速结果", false);
        speedDetails.setOnClickListener(view -> showSpeedDetails());
        append(download, speedDetails, 6);

        refresh = button("刷新状态", false);
        refresh.setOnClickListener(view -> query(null));
        append(page, refresh, 12);
        render(null);
    }

    private void pairDevice() {
        EditText input = new EditText(activity);
        input.setHint("粘贴 MD1000 配对码");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setMaxLines(3);
        LinearLayout field = column();
        field.setPadding(dp(22), dp(4), dp(22), 0);
        field.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("配对 MD1000").setView(field)
                .setNegativeButton("取消", null).setPositiveButton("连接", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = input.getText().toString().trim();
            try {
                ProxyControlClient.parse(value);
                settings.edit().putString(PAIRING, CloudAir.encrypt(value)).apply();
                report = null;
                dialog.dismiss();
                query(null);
            } catch (Exception error) {
                input.setError("请粘贴完整的 MD1000 配对码");
            }
        }));
        dialog.show();
    }

    private String delayLabel(String node) {
        JSONObject delays = report == null ? null : report.optJSONObject("delays_ms");
        int latency = delays == null ? 0 : delays.optInt(node);
        return latency > 0 ? latency + " ms" : "暂无延迟";
    }

    private JSONObject speedRound() {
        JSONObject speed = report == null ? null : report.optJSONObject("speed");
        return speed == null ? null : speed.optJSONObject("latest");
    }

    private String rate(double value) {
        NumberFormat number = NumberFormat.getNumberInstance();
        number.setMaximumFractionDigits(1);
        return number.format(value) + " Mbps";
    }

    private final class QuotaRow {
        private final TextView percent;
        private final ProgressBar remainingBar;
        private final TextView amount;
        private final TextView updated;

        QuotaRow(LinearLayout parent, String title, int margin) {
            LinearLayout row = column();
            LinearLayout heading = new LinearLayout(activity);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.addView(text(title, 15, AppUi.INK), new LinearLayout.LayoutParams(0, -2, 1));
            percent = text("—", 15, AppUi.TEAL);
            percent.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            heading.addView(percent);
            row.addView(heading);

            remainingBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            remainingBar.setMax(1000);
            remainingBar.setIndeterminate(false);
            remainingBar.setProgressBackgroundTintList(ColorStateList.valueOf(AppUi.SELECTED));
            remainingBar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams barSize = new LinearLayout.LayoutParams(-1, dp(8));
            barSize.topMargin = dp(4);
            row.addView(remainingBar, barSize);

            amount = text("等待订阅余量", 14, AppUi.INK);
            updated = text("", 12, AppUi.MUTED);
            append(row, amount, 4);
            row.addView(updated);
            append(parent, row, margin);
        }

        void render(JSONObject quota) {
            long total = quota == null ? 0 : quota.optLong("total_bytes");
            remainingBar.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
            if (total <= 0) {
                percent.setText("—");
                percent.setTextColor(AppUi.MUTED);
                amount.setText("等待订阅余量");
                updated.setVisibility(View.GONE);
                return;
            }
            long remaining = Math.max(0, Math.min(total, quota.optLong("remaining_bytes")));
            double ratio = (double) remaining / total;
            NumberFormat fraction = NumberFormat.getPercentInstance();
            fraction.setMaximumFractionDigits(1);
            int color = ratio <= 0.15 ? 0xFF9C5313 : AppUi.TEAL;
            percent.setText(fraction.format(ratio));
            percent.setTextColor(color);
            remainingBar.setProgressTintList(ColorStateList.valueOf(color));
            remainingBar.setProgress((int) Math.round(ratio * remainingBar.getMax()));

            NumberFormat quantity = NumberFormat.getNumberInstance();
            quantity.setMaximumFractionDigits(2);
            double gibibyte = 1L << 30;
            amount.setText("剩余 " + quantity.format(remaining / gibibyte) + " / " + quantity.format(total / gibibyte) + " GiB");
            try {
                Date timestamp = new Date(OffsetDateTime.parse(quota.optString("updated_at")).toInstant().toEpochMilli());
                updated.setText("订阅更新于 " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(timestamp));
                updated.setVisibility(View.VISIBLE);
            } catch (DateTimeParseException error) {
                updated.setVisibility(View.GONE);
            }
        }
    }

    private String speedSummary() {
        JSONObject speed = report == null ? null : report.optJSONObject("speed");
        boolean running = speed != null && speed.optBoolean("running");
        JSONObject round = speedRound();
        if (round == null) return running ? "正在测下载速度…" : "等待第一次自动测速";
        String prefix = running ? "正在测下载速度…\n" : "";
        String time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(new Date(round.optLong("finished_at") * 1000));
        JSONArray samples = round.optJSONArray("samples");
        int total = samples == null ? 0 : samples.length();
        int successful = 0;
        double fastest = 0;
        for (int index = 0; index < total; index++) {
            JSONObject sample = samples.optJSONObject(index);
            if (sample == null || sample.isNull("mbps")) continue;
            successful++;
            fastest = Math.max(fastest, sample.optDouble("mbps", 0));
        }
        String result;
        if (round.optString("outcome").equals("no_candidates")) result = "暂无通过延迟检查的节点";
        else if (successful == 0) result = "未取得完整下载样本";
        else result = "最快 " + rate(fastest) + " · " + successful + "/" + total + " 成功";
        return prefix + "上轮 " + time + "\n" + result;
    }

    private void showSpeedDetails() {
        JSONObject round = speedRound();
        if (round == null) return;
        JSONArray samples = round.optJSONArray("samples");
        if (samples == null) return;
        StringBuilder detail = new StringBuilder();
        for (int index = 0; index < samples.length(); index++) {
            JSONObject sample = samples.optJSONObject(index);
            if (sample == null) continue;
            if (detail.length() > 0) detail.append("\n\n");
            detail.append(sample.optString("node")).append('\n');
            detail.append(sample.optInt("delay_ms")).append(" ms · ");
            detail.append(sample.isNull("mbps") ? "下载未完成" : rate(sample.optDouble("mbps")));
        }
        new AlertDialog.Builder(activity).setTitle("最近一轮下载测速").setMessage(detail.toString())
                .setPositiveButton("关闭", null).show();
    }

    private void toggleDevice() {
        JSONObject device = report == null ? null : report.optJSONObject("device");
        if (device != null) action("enabled", !device.optBoolean("enabled"));
    }

    private void action(String key, Object value) {
        JSONObject body = new JSONObject();
        try {
            query(body.put(key, value));
        } catch (JSONException error) {
            render("无法生成控制请求");
        }
    }

    private void query(JSONObject data) {
        if (!active || busy || !paired()) return;
        removeCallbacks(followUp);
        int version = generation;
        String encrypted = settings.getString(PAIRING, "");
        busy = true;
        render(data == null ? "正在读取状态…" : "正在应用…");
        worker.execute(() -> {
            JSONObject result = null;
            String address = "";
            String error = null;
            try {
                char[] pairing = CloudAir.decrypt(encrypted);
                ProxyControlClient client;
                try {
                    client = ProxyControlClient.parse(new String(pairing));
                } finally {
                    Arrays.fill(pairing, '\0');
                }
                address = client.host + ":" + client.port;
                if (data != null) {
                    try {
                        client.request("/v2/device", data);
                    } catch (ProxyControlClient.ControlException problem) {
                        error = problem.getMessage();
                    }
                }
                result = client.status();
            } catch (SSLException problem) {
                error = "设备证书校验失败，请核对配对码";
            } catch (ProxyControlClient.ControlException problem) {
                error = problem.getMessage();
            } catch (Exception problem) {
                error = "连接失败，请检查手机与 MD1000 的局域网连接";
            }
            JSONObject reply = result;
            String label = address;
            String warning = error;
            activity.runOnUiThread(() -> {
                if (!active || version != generation) return;
                busy = false;
                report = reply;
                if (!label.isEmpty()) endpoint.setText("MD1000 · " + label);
                render(warning);
                postDelayed(followUp, 5000);
            });
        });
    }

    private boolean paired() { return !settings.getString(PAIRING, "").isEmpty(); }

    private boolean running() { return report != null && report.optString("state").equals("active"); }

    private void render(String message) {
        boolean running = running();
        JSONObject device = report == null ? null : report.optJSONObject("device");
        boolean enabled = device != null && device.optBoolean("enabled");
        boolean available = device != null && device.optBoolean("available");
        String mode = device == null ? "" : device.optString("mode");
        String status;
        String note;
        if (device != null) {
            status = enabled ? "规则代理已启用" : "正常 Wi-Fi";
            String modeLabel = mode.equals("download") ? "下载模式" : "远程模式";
            status += " · " + modeLabel;
            note = available ? "IPv4 TCP 按规则分流。IPv6 和 UDP 走原路由。"
                    : "当前设备或模式暂不可用，保持原来的网络路径。";
        } else if (report != null) {
            status = "本机接入不可用";
            note = report.optString("device_error", "等待读取 Nwrt 路由器状态");
        } else {
            status = paired() ? "等待读取本机状态" : "请先配对 MD1000";
            note = "";
        }
        deviceInfo.setText(status);
        summary.setText(message == null ? note : message);
        JSONObject quotas = report == null ? null : report.optJSONObject("quotas");
        subscriptionA.render(quotas == null ? null : quotas.optJSONObject("subscription-a"));
        subscriptionB.render(quotas == null ? null : quotas.optJSONObject("subscription-b"));
        pair.setEnabled(!busy);
        refresh.setEnabled(paired() && !busy);
        allowDevice.setEnabled((enabled || available) && !busy);
        allowDevice.setText(enabled ? "关闭本机接入" : "启用本机接入");
        showMode(remoteMode, mode.equals("remote"), device != null && !busy);
        showMode(downloadMode, mode.equals("download"), device != null && !busy);
        remoteNode.setText(running ? nodeLabel("remote", report.optJSONObject("remote")) : "—");
        downloadNode.setText(running ? nodeLabel("download", report.optJSONObject("download")) : "—");
        speedInfo.setText(speedSummary());
        JSONObject round = speedRound();
        JSONArray samples = round == null ? null : round.optJSONArray("samples");
        speedDetails.setEnabled(samples != null && samples.length() > 0 && !busy);
    }

    private String nodeLabel(String key, JSONObject group) {
        if (group == null || group.optString("node").equals("REJECT")) return "暂无可用节点";
        String mode = key.equals("remote") ? (group.optBoolean("fixed") ? "手动" : "自动")
                : (report.optBoolean("benchmark") ? "自动测速" : "已暂停测速");
        String node = group.optString("node", "等待节点载入");
        return mode + " · " + node + "\n" + delayLabel(node);
    }

    void activate() {
        active = true;
        busy = false;
        if (paired()) query(null);
        else render(null);
    }

    void deactivate() {
        active = false;
        generation++;
        removeCallbacks(followUp);
    }

    void destroy() {
        deactivate();
        worker.shutdownNow();
    }

    private LinearLayout card(LinearLayout page, String title) {
        LinearLayout card = column();
        card.setPadding(dp(15), dp(12), dp(15), dp(12));
        card.setBackground(AppUi.shape(activity, Color.WHITE, 18, AppUi.LINE));
        TextView name = text(title, 17, AppUi.INK);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(name);
        append(page, card, 12);
        return card;
    }

    private Button button(String title, boolean primary) {
        Button button = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setText(title);
        button.setTextColor(primary ? Color.WHITE : AppUi.TEAL);
        button.setBackground(AppUi.action(activity, primary ? AppUi.TEAL : AppUi.SELECTED, 14, 0));
        return button;
    }

    private void showMode(Button button, boolean selected, boolean available) {
        button.setSelected(selected);
        button.setEnabled(available);
        button.setTextColor(selected ? Color.WHITE : AppUi.TEAL);
        button.setBackground(AppUi.action(activity, selected ? AppUi.TEAL : AppUi.SELECTED, 14, 0));
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private void append(LinearLayout parent, android.view.View child, int margin) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.topMargin = dp(margin);
        parent.addView(child, size);
    }

    private TextView text(String title, float size, int color) { return AppUi.text(activity, title, size, color); }
    private int dp(float value) { return AppUi.dp(activity, value); }
}
