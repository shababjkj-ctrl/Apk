package com.taalaguard.applock

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.switchmaterial.SwitchMaterial

data class InstalledAppItem(
    val name: String,
    val packageName: String,
    val icon: Drawable,
    var isLocked: Boolean
)

class MainActivity : AppCompatActivity() {

    private lateinit var adapter: InstalledAppsAdapter
    private var allApps: List<InstalledAppItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        LockedAppsPrefs.ensureDefaults(this)

        val btnAccessibility = findViewById<Button>(R.id.btnEnableAccessibility)
        val btnOverlay = findViewById<Button>(R.id.btnEnableOverlay)
        val radioGroup = findViewById<RadioGroup>(R.id.rgLockMode)
        val etPin = findViewById<EditText>(R.id.etMasterPin)
        val btnSavePin = findViewById<Button>(R.id.btnSavePin)
        val etSearch = findViewById<EditText>(R.id.etSearchApps)
        val recyclerView = findViewById<RecyclerView>(R.id.rvApps)

        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Overlay permission already granted", Toast.LENGTH_SHORT).show()
            }
        }

        etPin.setText(LockedAppsPrefs.getPinCode(this))
        btnSavePin.setOnClickListener {
            val newPin = etPin.text.toString().trim()
            if (newPin.length < 4) {
                Toast.makeText(this, "Enter at least 4 digits", Toast.LENGTH_SHORT).show()
            } else {
                LockedAppsPrefs.setPinCode(this, newPin)
                Toast.makeText(this, "PIN updated", Toast.LENGTH_SHORT).show()
            }
        }

        when (LockedAppsPrefs.getLockMode(this)) {
            LockMode.SILENT_BLOCK -> radioGroup.check(R.id.rbSilentBlock)
            LockMode.STRICT_BLOCK -> radioGroup.check(R.id.rbStrictBlock)
            LockMode.FAKE_CRASH -> radioGroup.check(R.id.rbFakeCrash)
            LockMode.PIN_LOCK -> radioGroup.check(R.id.rbPinLock)
        }

        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val selectedMode = when (checkedId) {
                R.id.rbStrictBlock -> LockMode.STRICT_BLOCK
                R.id.rbFakeCrash -> LockMode.FAKE_CRASH
                R.id.rbPinLock -> LockMode.PIN_LOCK
                else -> LockMode.SILENT_BLOCK
            }
            LockedAppsPrefs.setLockMode(this, selectedMode)
        }

        adapter = InstalledAppsAdapter { item, locked ->
            item.isLocked = locked
            LockedAppsPrefs.setAppLocked(this, item.packageName, locked)
        }

        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        allApps = loadInstalledLaunchableApps()
        adapter.submitList(allApps)

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim()?.lowercase().orEmpty()
                val filtered = if (query.isEmpty()) {
                    allApps
                } else {
                    allApps.filter {
                        it.name.lowercase().contains(query) ||
                            it.packageName.lowercase().contains(query)
                    }
                }
                adapter.submitList(filtered)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        updatePermissionLabels()
    }

    private fun updatePermissionLabels() {
        val tvStatus = findViewById<TextView>(R.id.tvPermissionStatus)
        val accessibilityOn = isAccessibilityServiceEnabled(this)
        val overlayOn = Settings.canDrawOverlays(this)
        tvStatus.text = "Accessibility: ${if (accessibilityOn) "ON" else "OFF"}  |  Overlay: ${if (overlayOn) "ON" else "OFF"}"
    }

    private fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.contains(packageName)
    }

    private fun loadInstalledLaunchableApps(): List<InstalledAppItem> {
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val lockedSet = LockedAppsPrefs.getLockedPackages(this)
        val resolved = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)

        return resolved
            .mapNotNull { info ->
                val pkg = info.activityInfo.packageName
                if (pkg == packageName) return@mapNotNull null
                InstalledAppItem(
                    name = info.loadLabel(pm).toString(),
                    packageName = pkg,
                    icon = info.loadIcon(pm),
                    isLocked = lockedSet.contains(pkg)
                )
            }
            .distinctBy { it.packageName }
            .sortedWith(compareByDescending<InstalledAppItem> { it.isLocked }.thenBy { it.name.lowercase() })
    }
}

class InstalledAppsAdapter(
    private val onToggle: (InstalledAppItem, Boolean) -> Unit
) : RecyclerView.Adapter<InstalledAppsAdapter.AppViewHolder>() {

    private var items: List<InstalledAppItem> = emptyList()

    fun submitList(list: List<InstalledAppItem>) {
        items = list
        notifyDataSetChanged()
    }

    class AppViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivIcon: ImageView = view.findViewById(R.id.ivAppIcon)
        val tvName: TextView = view.findViewById(R.id.tvAppName)
        val tvPkg: TextView = view.findViewById(R.id.tvPackageName)
        val swLock: SwitchMaterial = view.findViewById(R.id.swAppLock)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app_row, parent, false)
        return AppViewHolder(view)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        val item = items[position]
        holder.ivIcon.setImageDrawable(item.icon)
        holder.tvName.text = item.name
        holder.tvPkg.text = item.packageName
        holder.swLock.setOnCheckedChangeListener(null)
        holder.swLock.isChecked = item.isLocked
        holder.swLock.setOnCheckedChangeListener { _, isChecked ->
            onToggle(item, isChecked)
        }
    }

    override fun getItemCount(): Int = items.size
}
