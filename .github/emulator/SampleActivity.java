package com.my.newproject;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;

public class SampleActivity extends Activity {

    private double counter = 0;
    private String userName = "";
    private boolean ready = false;
    private ArrayList<String> names = new ArrayList<>();
    private HashMap<String, Object> data = new HashMap<>();
    private Intent intent = new Intent();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);
        initializeLogic();
    }

    private void initializeLogic() {
        counter = 5;
        userName = "Sketchware";
        names.add("first");
        if (counter > 3) {
            showMessage("Counter is big: " + counter);
        } else {
            ready = true;
        }
        for (int i = 0; i < 3; i++) {
            counter++;
        }
        greet(userName);
    }

    public void greet(String who) {
        Toast.makeText(getApplicationContext(), "Hello " + who, Toast.LENGTH_SHORT).show();
    }

    public double twice(double value) {
        return value * 2;
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        counter = 0;
    }

    private void showMessage(String message) {
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
    }
}
