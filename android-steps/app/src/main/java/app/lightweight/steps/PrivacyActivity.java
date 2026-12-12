package app.lightweight.steps;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

/** Объяснение для Health Connect: зачем приложению шаги (обязательный экран для запроса разрешений). */
public class PrivacyActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        TextView t = new TextView(this);
        t.setTextColor(0xFFECECEE);
        t.setTextSize(15);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        t.setPadding(pad, pad, pad, pad);
        t.setText("Light Weight Steps читает из Health Connect только количество шагов за сегодня и вчера. "
                + "Число шагов отправляется в ваш личный дневник Light Weight (по вашему ключу) и больше никуда. "
                + "Другие данные о здоровье приложение не читает и не записывает. "
                + "Отключить доступ можно в любой момент: Настройки → Health Connect → Light Weight Steps.");
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF0B0C10);
        sv.addView(t);
        setContentView(sv);
    }
}
