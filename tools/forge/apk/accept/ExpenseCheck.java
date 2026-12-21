package org.forge.expenses.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

/**
 * Независимая проверка установленного приложения. Нет зависимости от его классов,
 * доступа к файлу расходов или расчёта ожидаемой суммы кодом проверяемого проекта.
 * Каждый этап запускает Android в отдельном процессе после остановки предыдущего.
 */
public final class ExpenseCheck extends Instrumentation {
    private String phase;
    private ListView list;
    private EditText input;
    private Button add;
    private Button undo;
    private TextView total;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args.getString("phase");
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        try {
            Activity activity = startActivitySync(new Intent(Intent.ACTION_MAIN)
                .setClassName("org.forge.expenses.local", "org.forge.expenses.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            await(() -> {
                list = find(activity.getWindow().getDecorView(), ListView.class, null);
                if (list == null || list.getChildCount() == 0) return false;
                View header = list.getChildAt(0);
                input = find(header, EditText.class, null);
                add = find(header, Button.class, "Добавить");
                undo = find(header, Button.class, "Убрать последнюю");
                return input != null && add != null && undo != null && add.isEnabled();
            }, "экран ввода");
            sendStatus(1, progress("экран открыт"));
            scenario();
            finish(Activity.RESULT_OK, progress("PASS"));
        } catch (Throwable failure) {
            report.putString("failure", phase + " " + failure);
            finish(Activity.RESULT_CANCELED, report);
        }
    }

    private Bundle progress(String value) {
        Bundle result = new Bundle();
        result.putString("F32", phase + " " + value);
        return result;
    }

    private void scenario() throws Exception {
        switch (phase) {
            case "create":
                expect("0,00", 0);
                enter("120", true);
                expect("120,00", 1);
                enter("80", true);
                expect("200,00", 2);
                for (String invalid : new String[]{"", "0", "-5", "1,234"}) {
                    enter(invalid, false);
                    expect("200,00", 2);
                }
                rows(true);
                break;
            case "restart":
                expect("200,00", 2);
                rows(true);
                break;
            case "update":
                expect("200,00", 2);
                rows(false);
                ui(() -> { require(undo.performClick(), "кнопка отмены"); return true; });
                expect("120,00", 1);
                break;
            case "afterUndo":
                expect("120,00", 1);
                enter("0,05", true);
                expect("120,05", 2);
                break;
            default:
                throw new AssertionError("Неизвестный этап");
        }
    }

    private void enter(String text, boolean valid) throws Exception {
        ui(() -> {
            input.setText(text);
            require(add.performClick(), "кнопка добавления");
            if (!valid) require(input.getError() != null, "нет ошибки ввода");
            return true;
        });
    }

    private void expect(String sum, int count) throws Exception {
        await(() -> {
            // Нулевая строка — заголовок. Сумма отдельной записи может совпасть с итогом.
            if (!add.isEnabled() || list.getCount() != count + 1 || undo.isEnabled() != (count > 0)) return false;
            if (total == null) total = find(list.getChildAt(0), TextView.class, sum);
            return total != null && sum.contentEquals(total.getText());
        }, "итог " + sum + ", записей " + count);
    }

    private void rows(boolean chart) throws Exception {
        await(() -> {
            if (list.getChildCount() < 3) return false;
            for (int i = 1; i <= 2; i++) {
                View row = list.getChildAt(i);
                if (find(row, TextView.class, i == 1 ? "80,00" : "120,00") == null) return false;
                ProgressBar bar = find(row, ProgressBar.class, null);
                if (chart && (bar == null || !bar.isShown() || bar.getProgress() != (i == 1 ? 666 : 1000))) return false;
                if (!chart && bar != null && bar.isShown()) return false;
            }
            return true;
        }, chart ? "диаграмма двух записей" : "две записи без диаграммы");
    }

    private <T> T ui(Callable<T> read) throws Exception {
        FutureTask<T> task = new FutureTask<>(read);
        runOnMainSync(task);
        return task.get();
    }

    private void await(Callable<Boolean> condition, String expected) throws Exception {
        long end = SystemClock.elapsedRealtime() + 15000;
        while (SystemClock.elapsedRealtime() < end) {
            if (ui(condition)) return;
            SystemClock.sleep(100);
        }
        throw new AssertionError(expected);
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static <T extends View> T find(View root, Class<T> type, String label) {
        if (type.isInstance(root) && (label == null || label.contentEquals(((TextView) root).getText())))
            return type.cast(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                T match = find(group.getChildAt(i), type, label);
                if (match != null) return match;
            }
        }
        return null;
    }
}
