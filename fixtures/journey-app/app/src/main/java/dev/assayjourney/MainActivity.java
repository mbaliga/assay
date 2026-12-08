package dev.assayjourney;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Assay's journey fixture: one screen with a greeting journey to drive. It exists so the journeys
 * pipeline has a real app to install and run on an emulator; it has no security purpose.
 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad * 3, pad, pad);

        TextView title = new TextView(this);
        title.setText("Welcome");
        title.setTextSize(28);

        EditText name = new EditText(this);
        name.setHint("Your name");
        name.setContentDescription("Your name");
        name.setSingleLine(true);

        Button go = new Button(this);
        go.setText("Continue");

        TextView greeting = new TextView(this);
        greeting.setTextSize(22);

        go.setOnClickListener(v -> greeting.setText("Hello, " + name.getText().toString().trim()));

        root.addView(title);
        root.addView(name);
        root.addView(go);
        root.addView(greeting);
        setContentView(root);
    }
}
