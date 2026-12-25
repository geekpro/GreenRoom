package org.proninyaroslav.libretorrent.ui.base;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Bundle;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.utils.LocaleHelper;


public abstract class ThemeActivity extends AppCompatActivity implements SharedPreferences.OnSharedPreferenceChangeListener {

    private SettingsRepository pref;

    @Override
    protected void attachBaseContext(Context base) {
        SettingsRepository pref = RepositoryHelper.getSettingsRepository(base);
        String locale = pref.locale();
        Context context = LocaleHelper.wrapContext(base, locale);
        super.attachBaseContext(context);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        pref = RepositoryHelper.getSettingsRepository(getApplicationContext());
        /* Instead of the one for the starting window */
        setTheme(R.style.AppTheme);
        enableEdgeToEdge();
        super.onCreate(savedInstanceState);
        pref.registerOnSettingsChangeListener(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        pref.unregisterOnSettingsChangeListener(this);
    }

    private void enableEdgeToEdge() {
        /* Light icons on the dark UI, dark icons on the light one */
        SystemBarStyle systemBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT,
                (resources) -> (resources.getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES);
        EdgeToEdge.enable(this, systemBarStyle, systemBarStyle);
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        if (key == null) {
            return;
        }
        if (key.equals(getString(R.string.pref_key_locale))) {
            onLocaleChange();
        }
    }

    private void onLocaleChange() {
        LocaleHelper.setLocale(pref.locale());
        recreate();
    }
}