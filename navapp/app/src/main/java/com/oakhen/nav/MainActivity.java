package com.oakhen.nav;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shared UI chrome for both flavors: search + recents, intent API, buttons, banners.
 * The map and guidance engine are a {@link NavBackend} created by the flavor ({@link Backends}).
 */
public class MainActivity extends AppCompatActivity {
    private View searchPanel, navControls, banner, arrivedPanel, guideBanner, bottomBar;
    private TextView bannerText, listTitle, listEmpty, arrivedName, guideArrow, guideDist, guideText;
    private TextView statSpeed, statRemaining, statEta;
    private MaterialButton bannerBtn, btnMute, btnSimulate;
    private EditText searchBox;
    private ListView placeList;
    private CheckBox simulateToggle, carsToggle;

    private ParkView parkView;
    private RecentStore recents;
    private PlaceSearch search;
    private PlaceAdapter adapter;
    private NavBackend backend;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private NavRequest pendingRequest;
    private boolean muted, simulate, navigating;
    private Runnable afterPermission;

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), r -> {
                if (hasFinePermission()) {
                    Runnable cb = afterPermission;
                    afterPermission = null;
                    if (cb != null) cb.run();
                } else showPermissionBanner();
            });

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        recents = new RecentStore(this);
        search = new PlaceSearch(this);
        bindViews();
        addParkView();
        showRecents();
        backend = Backends.create(this);
        guideBanner.setTag(backend.ownsGuidanceUi());
        if (backend.ownsGuidanceUi()) findViewById(R.id.attribution).setVisibility(View.GONE); // the Google SDK shows its own
        if (savedInstanceState == null) captureIntent(getIntent());
        backend.begin(savedInstanceState);
        runPendingRequest();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        captureIntent(intent);
        runPendingRequest();
    }

    @Override protected void onStart() {
        super.onStart();
        backend.onStart();
        OverlayDriver.setFrameListener(parkView); // live frames -> park view (all builds)
    }
    @Override protected void onResume() { super.onResume(); backend.onResume(); }
    @Override protected void onPause() { backend.onPause(); super.onPause(); }
    @Override protected void onStop() {
        OverlayDriver.setFrameListener(null);
        parkView.hide();
        backend.onStop();
        super.onStop();
    }
    @Override public void onLowMemory() { super.onLowMemory(); backend.onLowMemory(); }
    @Override protected void onSaveInstanceState(@NonNull Bundle out) { super.onSaveInstanceState(out); backend.onSaveInstanceState(out); }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        search.shutdown();
        io.shutdownNow();
        backend.onDestroy();
        super.onDestroy();
    }

    /** Park-view card, bottom-right (above the attribution), on top of everything else. Hidden until live frames say otherwise. */
    private void addParkView() {
        parkView = new ParkView(this);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                ParkView.SIZE_PX, ParkView.SIZE_PX, android.view.Gravity.BOTTOM | android.view.Gravity.END);
        lp.setMargins(0, 0, 24, 64); // above the attribution text, clear of the left search panel
        ((ViewGroup) findViewById(R.id.root)).addView(parkView, lp);
    }

    // =====================================================================================
    // API for backends
    // =====================================================================================
    ViewGroup mapContainer() { return findViewById(R.id.map_container); }

    boolean isSimulate() { return simulate; }
    boolean isMuted() { return muted; }

    /** Runs cb once location permission is granted (asking if needed). */
    void ensureLocation(Runnable cb) {
        if (hasFinePermission()) { cb.run(); return; }
        afterPermission = cb;
        requestLocation();
    }

    void setNavigating(boolean nav) {
        navigating = nav;
        boolean own = Boolean.TRUE.equals(guideBanner.getTag());
        navControls.setVisibility(nav ? View.VISIBLE : View.GONE);
        guideBanner.setVisibility(nav && !own ? View.VISIBLE : View.GONE);
        bottomBar.setVisibility(nav && !own ? View.VISIBLE : View.GONE);
        searchPanel.setVisibility(nav ? View.GONE : View.VISIBLE);
        if (nav) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (nav) arrivedPanel.setVisibility(View.GONE);
    }

    boolean isNavigating() { return navigating; }

    /** Only used by backends without their own guidance UI (osm). */
    void showGuidance(String arrow, String dist, String text, String speed, String remaining, String eta) {
        guideArrow.setText(arrow);
        guideDist.setText(dist);
        guideText.setText(text);
        statSpeed.setText(speed);
        statRemaining.setText(remaining);
        statEta.setText(eta);
    }

    void onArrived(@Nullable Place p) {
        setNavigating(false);
        arrivedName.setText(p != null ? p.name : "");
        arrivedPanel.setVisibility(View.VISIBLE);
    }

    void showBanner(String text, @Nullable String btnLabel, @Nullable Runnable action) {
        bannerText.setText(text);
        if (btnLabel != null && action != null) {
            bannerBtn.setText(btnLabel);
            bannerBtn.setVisibility(View.VISIBLE);
            bannerBtn.setOnClickListener(v -> action.run());
        } else {
            bannerBtn.setVisibility(View.GONE);
        }
        banner.setVisibility(View.VISIBLE);
    }

    void hideBanner() { banner.setVisibility(View.GONE); }

    void hideBannerLater(long ms) { main.postDelayed(this::hideBanner, ms); }

    void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(searchBox.getWindowToken(), 0);
    }

    // =====================================================================================
    // permission
    // =====================================================================================
    private boolean hasFinePermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestLocation() {
        permissionLauncher.launch(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION});
    }

    private void showPermissionBanner() {
        if (shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
            showBanner(getString(R.string.err_permission), getString(R.string.err_permission_btn), this::requestLocation);
        } else {
            showBanner(getString(R.string.err_permission), getString(R.string.err_permission_settings),
                    () -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null))));
        }
    }

    // =====================================================================================
    // intent API: NAVIGATE / geo: / google.navigation:
    // =====================================================================================
    private void captureIntent(@Nullable Intent intent) {
        if (BuildConfig.DEBUG && intent != null && intent.getExtras() != null) {
            Bundle ex = intent.getExtras();
            Object la = ex.get("sim_lat"), ln = ex.get("sim_lng");
            if (la instanceof Number && ln instanceof Number) {
                // Debug builds only: start point for the simulated drive (emulators often have no GPS).
                backendOrDefer(() -> backend.setDebugOrigin(((Number) la).doubleValue(), ((Number) ln).doubleValue()));
                setSimulate(true);
            }
            if (ex.get("sim_cars") != null) setFakeCars(true);
        }
        NavRequest req = parseIntent(intent);
        if (req != null) pendingRequest = req;
    }

    // backend is created before captureIntent in onCreate, so this just runs
    private void backendOrDefer(Runnable r) { r.run(); }

    @Nullable
    private static NavRequest parseIntent(@Nullable Intent intent) {
        if (intent == null) return null;
        String action = intent.getAction();
        if (NavRequest.ACTION_NAVIGATE.equals(action)) {
            Bundle ex = intent.getExtras();
            return ex == null ? null : NavRequest.fromExtras(ex.get("lat"), ex.get("lng"), ex.get("name"));
        }
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            return NavRequest.fromUri(intent.getData().toString());
        }
        return null;
    }

    private void runPendingRequest() {
        final NavRequest req = pendingRequest;
        if (req == null) return;
        pendingRequest = null;
        if (req.hasCoords) {
            navigateTo(new Place(req.name != null ? req.name : getString(R.string.destination_fallback), "", req.lat, req.lng));
        } else {
            io.execute(() -> {
                Place p = search.firstMatch(req.name);
                main.post(() -> {
                    if (isDestroyed()) return;
                    if (p == null) Toast.makeText(this, getString(R.string.query_not_found, req.name), Toast.LENGTH_LONG).show();
                    else navigateTo(p);
                });
            });
        }
    }

    private void navigateTo(Place p) {
        recents.add(p);
        hideKeyboard();
        backend.navigateTo(p);
    }

    // =====================================================================================
    // views
    // =====================================================================================
    private void bindViews() {
        searchPanel = findViewById(R.id.search_panel);
        navControls = findViewById(R.id.nav_controls);
        banner = findViewById(R.id.banner);
        arrivedPanel = findViewById(R.id.arrived_panel);
        guideBanner = findViewById(R.id.guide_banner);
        bottomBar = findViewById(R.id.bottom_bar);
        bannerText = findViewById(R.id.banner_text);
        bannerBtn = findViewById(R.id.banner_btn);
        listTitle = findViewById(R.id.list_title);
        listEmpty = findViewById(R.id.list_empty);
        arrivedName = findViewById(R.id.arrived_name);
        guideArrow = findViewById(R.id.guide_arrow);
        guideDist = findViewById(R.id.guide_dist);
        guideText = findViewById(R.id.guide_text);
        statSpeed = findViewById(R.id.stat_speed);
        statRemaining = findViewById(R.id.stat_remaining);
        statEta = findViewById(R.id.stat_eta);
        searchBox = findViewById(R.id.search_box);
        placeList = findViewById(R.id.place_list);
        simulateToggle = findViewById(R.id.simulate_toggle);
        carsToggle = findViewById(R.id.cars_toggle);
        btnMute = findViewById(R.id.btn_mute);
        btnSimulate = findViewById(R.id.btn_simulate);

        adapter = new PlaceAdapter();
        placeList.setAdapter(adapter);
        placeList.setOnItemClickListener((parent, view, pos, id) -> navigateTo(adapter.getItem(pos)));
        placeList.setEmptyView(listEmpty);

        // Search on submit only (Nominatim policy: no search-as-you-type).
        searchBox.setOnEditorActionListener((v, actionId, e) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { submitSearch(); return true; }
            return false;
        });
        findViewById(R.id.search_btn).setOnClickListener(v -> submitSearch());

        findViewById(R.id.btn_stop).setOnClickListener(v -> backend.stopNavigation());
        btnMute.setOnClickListener(v -> {
            muted = !muted;
            backend.setMuted(muted);
            btnMute.setText(muted ? R.string.btn_unmute : R.string.btn_mute);
        });
        findViewById(R.id.btn_recenter).setOnClickListener(v -> backend.recenter());
        findViewById(R.id.btn_overview).setOnClickListener(v -> backend.showOverview());
        findViewById(R.id.arrived_done).setOnClickListener(v -> arrivedPanel.setVisibility(View.GONE));

        if (BuildConfig.DEBUG) { // simulator + fake cars are debug-build features
            simulateToggle.setVisibility(View.VISIBLE);
            carsToggle.setVisibility(View.VISIBLE);
            btnSimulate.setVisibility(View.VISIBLE);
            simulateToggle.setOnCheckedChangeListener((b, checked) -> { if (checked != simulate) setSimulate(checked); });
            carsToggle.setOnCheckedChangeListener((b, checked) -> backend.setFakeCars(checked));
            btnSimulate.setOnClickListener(v -> setSimulate(!simulate));
        }
    }

    private void setSimulate(boolean on) {
        simulate = on;
        simulateToggle.setChecked(on);
        btnSimulate.setText(on ? R.string.btn_simulate_on : R.string.btn_simulate_off);
        backend.setSimulate(on);
    }

    private void setFakeCars(boolean on) {
        carsToggle.setChecked(on); // triggers backend.setFakeCars via the listener
    }

    // ---- search ----
    private void submitSearch() {
        String q = searchBox.getText().toString().trim();
        hideKeyboard();
        if (q.isEmpty()) { showRecents(); return; }
        listTitle.setText(R.string.searching);
        adapter.setItems(new ArrayList<>());
        listEmpty.setText(R.string.searching);
        search.search(q, new PlaceSearch.Callback() {
            @Override public void onResults(List<Place> places, String source) {
                listTitle.setText(getString(R.string.results_title) + " · " + source);
                listEmpty.setText(R.string.no_results);
                adapter.setItems(places);
            }

            @Override public void onError(String message) {
                listTitle.setText(R.string.results_title);
                listEmpty.setText(getString(R.string.search_error, message));
                adapter.setItems(new ArrayList<>());
            }
        });
    }

    private void showRecents() {
        listTitle.setText(R.string.recent_title);
        listEmpty.setText(R.string.recent_empty);
        adapter.setItems(recents.load());
    }

    private final class PlaceAdapter extends ArrayAdapter<Place> {
        PlaceAdapter() { super(MainActivity.this, 0, new ArrayList<>()); }

        void setItems(List<Place> items) {
            clear();
            addAll(items);
            notifyDataSetChanged();
        }

        @NonNull @Override
        public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            View v = convertView != null ? convertView : LayoutInflater.from(getContext()).inflate(R.layout.item_place, parent, false);
            Place p = getItem(position);
            ((TextView) v.findViewById(R.id.place_name)).setText(p.name);
            TextView addr = v.findViewById(R.id.place_addr);
            addr.setText(p.address);
            addr.setVisibility(p.address == null || p.address.isEmpty() ? View.GONE : View.VISIBLE);
            return v;
        }
    }
}
