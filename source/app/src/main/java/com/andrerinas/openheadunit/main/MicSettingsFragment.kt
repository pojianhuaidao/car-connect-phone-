package com.andrerinas.openheadunit.main

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.main.settings.SettingItem
import com.andrerinas.openheadunit.main.settings.SettingsAdapter
import com.andrerinas.openheadunit.utils.Settings
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.content.Intent
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MicSettingsFragment : Fragment() {
    private lateinit var settings: Settings
    private lateinit var recyclerView: RecyclerView
    private lateinit var settingsAdapter: SettingsAdapter
    private lateinit var toolbar: MaterialToolbar

    // Debounced auto-save job; cancelled on destroy to avoid leaks.
    private var saveJob: Job? = null

    // Pending states
    private var pendingMicSampleRate: Int? = null
    private var pendingMicInputSource: Int? = null
    private var pendingMicEchoCanceler: Boolean? = null
    private var pendingMicNoiseSuppressor: Boolean? = null
    private var pendingMicAutoGainControl: Boolean? = null

    private var hasChanges = false
    private var requiresRestart = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_mic_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        settings = App.provide(requireContext()).settings

        // Initialize pending state
        pendingMicSampleRate = settings.micSampleRate
        pendingMicInputSource = settings.micInputSource
        pendingMicEchoCanceler = settings.micEchoCanceler
        pendingMicNoiseSuppressor = settings.micNoiseSuppressor
        pendingMicAutoGainControl = settings.micAutoGainControl

        // Intercept back press
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackPress()
            }
        })

        toolbar = view.findViewById(R.id.toolbar)
        settingsAdapter = SettingsAdapter()
        recyclerView = view.findViewById(R.id.recycler_view)
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        recyclerView.adapter = settingsAdapter

        updateSettingsList()
        setupToolbar()
    }

    override fun onDestroyView() {
        saveJob?.cancel()
        super.onDestroyView()
    }

    private fun setupToolbar() {
        toolbar.setNavigationOnClickListener {
            handleBackPress()
        }
    }

    private fun handleBackPress() {
        // Auto-save: flush pending changes synchronously before leaving.
        saveJob?.cancel()
        saveSettings()
        findNavController().navigateUp()
    }

    private fun saveSettings() {
        pendingMicSampleRate?.let { settings.micSampleRate = it }
        pendingMicInputSource?.let { settings.micInputSource = it }
        pendingMicEchoCanceler?.let { settings.micEchoCanceler = it }
        pendingMicNoiseSuppressor?.let { settings.micNoiseSuppressor = it }
        pendingMicAutoGainControl?.let { settings.micAutoGainControl = it }

        if (requiresRestart) {
            if (App.provide(requireContext()).commManager.isConnected) {
                Toast.makeText(context, getString(R.string.stopping_service), Toast.LENGTH_SHORT).show()
                val stopServiceIntent = Intent(requireContext(), AapService::class.java).apply {
                    action = AapService.ACTION_STOP_SERVICE
                }
                ContextCompat.startForegroundService(requireContext(), stopServiceIntent)
            }
        }

        hasChanges = false
        requiresRestart = false
        Toast.makeText(context, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show()
    }

    private fun checkChanges() {
        val anyChange = pendingMicSampleRate != settings.micSampleRate ||
                pendingMicInputSource != settings.micInputSource ||
                pendingMicEchoCanceler != settings.micEchoCanceler ||
                pendingMicNoiseSuppressor != settings.micNoiseSuppressor ||
                pendingMicAutoGainControl != settings.micAutoGainControl

        hasChanges = anyChange
        // All mic settings currently require a restart to apply to the MicRecorder session
        requiresRestart = anyChange

        // Auto-save: debounce so rapid toggles do not hammer the storage.
        if (hasChanges) {
            saveJob?.cancel()
            saveJob = viewLifecycleOwner.lifecycleScope.launch {
                delay(600)
                saveSettings()
            }
        }
    }

    private fun updateSettingsList() {
        val scrollState = recyclerView.layoutManager?.onSaveInstanceState()
        val items = mutableListOf<SettingItem>()

        items.add(SettingItem.CategoryHeader("micSettings", R.string.microphone_settings))

        // Mic Sample Rate
        items.add(SettingItem.SettingEntry(
            stableId = "micSampleRate",
            nameResId = R.string.mic_sample_rate,
            value = "${pendingMicSampleRate} Hz",
            onClick = { _ ->
                val nextRate = Settings.getNextMicSampleRate(pendingMicSampleRate!!)
                pendingMicSampleRate = nextRate
                checkChanges()
                updateSettingsList()
            }
        ))

        // Mic Input Source
        val inputSourceTitles = resources.getStringArray(R.array.mic_input_sources)
        items.add(SettingItem.SettingEntry(
            stableId = "micInputSource",
            nameResId = R.string.mic_input_source,
            value = inputSourceTitles.getOrElse(pendingMicInputSource!!) { getString(R.string.not_set) },
            onClick = { _ ->
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.mic_input_source)
                    .setSingleChoiceItems(inputSourceTitles, pendingMicInputSource!!) { dialog, which ->
                        pendingMicInputSource = which
                        checkChanges()
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        // Echo Canceler
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "micEchoCanceler",
            nameResId = R.string.mic_echo_canceler,
            descriptionResId = if (AcousticEchoCanceler.isAvailable())
                R.string.mic_echo_canceler_description else R.string.mic_feature_unsupported,
            isChecked = pendingMicEchoCanceler ?:false,
            isEnabled = AcousticEchoCanceler.isAvailable(),
            onCheckedChanged = { isChecked ->
                pendingMicEchoCanceler = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        // Noise Suppressor
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "micNoiseSuppressor",
            nameResId = R.string.mic_noise_suppressor,
            descriptionResId = if (NoiseSuppressor.isAvailable())
                R.string.mic_noise_suppressor_description else R.string.mic_feature_unsupported,
            isChecked = pendingMicNoiseSuppressor ?:false,
            isEnabled = NoiseSuppressor.isAvailable(),
            onCheckedChanged = { isChecked ->
                pendingMicNoiseSuppressor = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        // Auto Gain Control
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "micAutoGainControl",
            nameResId = R.string.mic_auto_gain_control,
            descriptionResId = if (AutomaticGainControl.isAvailable())
                R.string.mic_auto_gain_control_description else R.string.mic_feature_unsupported,
            isChecked = pendingMicAutoGainControl ?:false,
            isEnabled = AutomaticGainControl.isAvailable(),
            onCheckedChanged = { isChecked ->
                pendingMicAutoGainControl = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        settingsAdapter.submitList(items) {
            scrollState?.let { recyclerView.layoutManager?.onRestoreInstanceState(it) }
        }
    }
}
