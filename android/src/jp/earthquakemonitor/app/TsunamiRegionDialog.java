package jp.earthquakemonitor.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

final class TsunamiRegionDialog {
    private final TsunamiAlerts alerts;
    private final EditText search;
    private final ListView list;
    private final TextView status;
    private final TextView selected;
    private final List<TsunamiRegions.Region> regions;
    private final List<TsunamiRegions.Region> results = new ArrayList<>();
    private final ArrayAdapter<TsunamiRegions.Region> adapter;
    private TsunamiRegions.Region selection;
    private final AlertDialog dialog;

    TsunamiRegionDialog(Activity activity, TsunamiAlerts alerts, Runnable preview, Runnable source,
                        Runnable notificationSettings) {
        this.alerts = alerts;
        selection = alerts.region();
        regions = TsunamiRegions.all(activity);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(padding, 0, padding, 0);
        status = new TextView(activity);
        content.addView(status);
        TextView help = new TextView(activity);
        help.setText("市町村名で検索し、お住まいの沿岸に対応する津波予報区を選んでください。");
        content.addView(help);

        search = new EditText(activity);
        search.setSingleLine();
        search.setHint("市町村名・予報区名");
        content.addView(search);
        selected = new TextView(activity);
        content.addView(selected);
        list = new ListView(activity);
        int listHeight = activity.getResources().getDisplayMetrics().heightPixels / 3;
        content.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight));

        Button official = new Button(activity);
        official.setText("気象庁の対応表を開く");
        official.setOnClickListener(view -> source.run());
        Button notification = new Button(activity);
        notification.setText("バックグラウンド受信の設定");
        notification.setOnClickListener(view -> {
            dismiss();
            notificationSettings.run();
        });
        LinearLayout links = new LinearLayout(activity);
        links.addView(official, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        links.addView(notification, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        content.addView(links);

        dialog = new AlertDialog.Builder(activity).setTitle("津波警報を受け取る地域")
                .setView(content)
                .setPositiveButton("登録する", (d, which) -> alerts.register(selection))
                .setNeutralButton("表示テスト", (d, which) -> preview.run())
                .setNegativeButton("閉じる", null)
                .create();

        if (alerts.region() != null) {
            Button remove = new Button(activity);
            remove.setText("登録を解除");
            remove.setOnClickListener(view -> {
                alerts.register(null);
                dismiss();
            });
            content.addView(remove);
        }

        adapter = new ArrayAdapter<TsunamiRegions.Region>(activity, android.R.layout.simple_list_item_2, results) {
            @Override
            public View getView(int position, View recycled, ViewGroup parent) {
                View row = recycled == null
                        ? activity.getLayoutInflater().inflate(android.R.layout.simple_list_item_2, parent, false)
                        : recycled;
                TsunamiRegions.Region region = getItem(position);
                if (region != null) {
                    TextView name = row.findViewById(android.R.id.text1);
                    TextView detail = row.findViewById(android.R.id.text2);
                    name.setText((region == selection ? "✓ " : "") + region.name);
                    detail.setText(region.description(search.getText().toString()));
                }
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, row, position, id) -> {
            selection = adapter.getItem(position);
            adapter.notifyDataSetChanged();
            updateSelection();
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                filter(text.toString());
            }
            @Override public void afterTextChanged(Editable input) {}
        });
        dialog.setOnShowListener(d -> {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            filter("");
            update(alerts.state());
        });
    }

    void show() {
        dialog.show();
    }

    boolean isShowing() {
        return dialog.isShowing();
    }

    void dismiss() {
        dialog.dismiss();
    }

    private void filter(String query) {
        results.clear();
        for (TsunamiRegions.Region region : regions) {
            if (region.matches(query)) results.add(region);
        }
        adapter.notifyDataSetChanged();
        updateSelection();
    }

    private void updateSelection() {
        String choice = selection == null ? "予報区を選択してください" : "選択中　" + selection.name;
        if (results.isEmpty()) choice += "\n一致する予報区がありません";
        selected.setText(choice);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(selection != null);
    }

    void update(TsunamiAlerts.State state) {
        if (state.region == null) {
            status.setText("未登録");
        } else if (state.stale) {
            status.setText("登録済み　" + state.region.name + "\n最新情報を確認できません");
        } else {
            status.setText("登録済み　" + state.region.name + (state.checked ? "" : "\n気象庁の発表を確認中"));
        }
    }
}
