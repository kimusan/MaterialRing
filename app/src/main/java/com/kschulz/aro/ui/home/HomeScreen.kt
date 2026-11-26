package com.kschulz.aro.ui.home

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bloodtype
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kschulz.aro.data.ble.ConnectionState
import com.kschulz.aro.data.ble.RingPayloads
import com.kschulz.aro.data.model.BpSource
import com.kschulz.aro.data.model.Profile
import com.kschulz.aro.data.model.SleepSession
import com.kschulz.aro.ui.profile.ProfileEditorDialog
import com.kschulz.aro.ui.profile.ProfileSwitcherDialog
import com.kschulz.aro.ui.profile.profileSummaryLine

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel = hiltViewModel(),
    modifier: Modifier = Modifier,
    onOpenHistory: (com.kschulz.aro.ui.history.HistoryMetric) -> Unit = {},
) {
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val connected by viewModel.connected.collectAsStateWithLifecycle()
    val boundRing by viewModel.boundRing.collectAsStateWithLifecycle()
    val liveHr by viewModel.liveHeartRate.collectAsStateWithLifecycle()
    val latestHr by viewModel.latestHr.collectAsStateWithLifecycle()
    val battery by viewModel.battery.collectAsStateWithLifecycle()
    val today by viewModel.today.collectAsStateWithLifecycle()
    val bp by viewModel.latestBp.collectAsStateWithLifecycle()
    val spo2 by viewModel.latestSpo2.collectAsStateWithLifecycle()
    val temperature by viewModel.latestTemperature.collectAsStateWithLifecycle()
    val stress by viewModel.latestStress.collectAsStateWithLifecycle()
    val featureSupport by viewModel.featureSupport.collectAsStateWithLifecycle()
    val sleep by viewModel.latestSleep.collectAsStateWithLifecycle()
    val latestDaySleepSessions by viewModel.latestDaySleepSessions.collectAsStateWithLifecycle()
    val batteryPoints by viewModel.bodyBattery.collectAsStateWithLifecycle()
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val allProfiles by viewModel.allProfiles.collectAsStateWithLifecycle()
    val profile by viewModel.profileName.collectAsStateWithLifecycle()
    val syncing by viewModel.syncing.collectAsStateWithLifecycle()
    val lastSync by viewModel.lastSync.collectAsStateWithLifecycle()
    val measurement by viewModel.measurement.collectAsStateWithLifecycle()

    var showProfileSwitcher by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<Profile?>(null) }
    var isOnboardingEditor by remember { mutableStateOf(false) }
    var infoTopic by remember { mutableStateOf<MetricInfoTopic?>(null) }

    val pullRefreshState = rememberPullToRefreshState()

    if (pullRefreshState.isRefreshing) {
        LaunchedEffect(true) {
            if (!syncing) {
                viewModel.syncNow()
            }
        }
    }

    LaunchedEffect(syncing) {
        if (syncing) {
            pullRefreshState.startRefresh()
        } else {
            pullRefreshState.endRefresh()
        }
    }

    LaunchedEffect(Unit) { viewModel.ensureDefaultProfile() }

    infoTopic?.let { topic ->
        MetricInfoDialog(topic = topic, onDismiss = { infoTopic = null })
    }

    if (showProfileSwitcher) {
        ProfileSwitcherDialog(
            profiles = allProfiles,
            activeProfileId = activeProfile?.id ?: -1L,
            onSwitch = { viewModel.switchProfile(it) },
            onEdit = { p ->
                showProfileSwitcher = false
                isOnboardingEditor = false
                editingProfile = p
            },
            onAddNew = {
                showProfileSwitcher = false
                isOnboardingEditor = false
                editingProfile = Profile(id = 0, name = "", createdAtEpochMs = System.currentTimeMillis())
            },
            onDismiss = { showProfileSwitcher = false },
        )
    }

    editingProfile?.let { target ->
        ProfileEditorDialog(
            initial = target,
            isOnboarding = isOnboardingEditor,
            onDismiss = { editingProfile = null },
            onSave = { saved ->
                viewModel.saveProfile(saved)
                editingProfile = null
            },
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(pullRefreshState.nestedScrollConnection),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AssistChip(
                            onClick = { showProfileSwitcher = true },
                            label = {
                                Text(
                                    text = profile ?: "No profile",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Person,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = "Switch or edit profile",
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                    }
                    val ringLabel = boundRing?.displayName?.let { "$it  •  " } ?: ""
                    val stateText = when (connectionState) {
                        ConnectionState.CONNECTED -> "${ringLabel}Connected"
                        ConnectionState.CONNECTING -> "${ringLabel}Connecting..."
                        ConnectionState.DISCONNECTED -> "${ringLabel}Not connected"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (connected) Icons.Filled.BluetoothConnected else Icons.Filled.BluetoothDisabled,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp).padding(end = 4.dp),
                            tint = when (connectionState) {
                                ConnectionState.CONNECTED -> MaterialTheme.colorScheme.primary
                                ConnectionState.CONNECTING -> MaterialTheme.colorScheme.tertiary
                                ConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.error
                            },
                        )
                        Text(
                            text = stateText,
                            style = MaterialTheme.typography.bodySmall,
                            color = when (connectionState) {
                                ConnectionState.CONNECTED -> MaterialTheme.colorScheme.primary
                                ConnectionState.CONNECTING -> MaterialTheme.colorScheme.tertiary
                                ConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.error
                            },
                        )
                    }
                }
                if (battery in 0..100) {
                    Text(
                        "${battery}%",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        Icons.Filled.BatteryFull,
                        contentDescription = "Ring battery",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            activeProfile?.let { currentProfile ->
                if (!currentProfile.isConfigured) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Complete your user profile",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Text(
                                    text = "Set height, weight, BP baseline & daily goals to calibrate your ring.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                            TextButton(
                                onClick = {
                                    isOnboardingEditor = true
                                    editingProfile = currentProfile
                                },
                            ) {
                                Text("Set up")
                            }
                        }
                    }
                } else {
                    Text(
                        text = profileSummaryLine(currentProfile),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            lastSync?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (measurement.active || measurement.statusMessage != null) {
                LiveMeasurementCard(
                    state = measurement,
                    onFinishEarly = { viewModel.finishMeasurementEarly() },
                    onStop = { viewModel.stopMeasurement() },
                    onRetry = {
                        if (measurement.type == RingPayloads.MEASURE_TYPE_BLOOD_PRESSURE) {
                            viewModel.startBpMeasurement()
                        } else if (measurement.type == RingPayloads.MEASURE_TYPE_SPO2) {
                            viewModel.startSpo2Measurement()
                        } else {
                            viewModel.startHrMeasurement()
                        }
                    },
                )
            }

            // Hero Activity Ring Card
            val stepGoal = activeProfile?.goalSteps ?: Profile.DEFAULT_GOAL_STEPS
            val calGoal = activeProfile?.goalCalories ?: Profile.DEFAULT_GOAL_CALORIES
            val distGoal = activeProfile?.goalDistanceMeters ?: Profile.DEFAULT_GOAL_DISTANCE_METERS
            val stepsToday = today?.steps ?: 0
            val calToday = today?.calories ?: 0
            val distToday = today?.distanceMeters ?: 0

            Card(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onOpenHistory(com.kschulz.aro.ui.history.HistoryMetric.STEPS) },
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        com.kschulz.aro.ui.history.ConcentricActivityRings(
                            stepsProgress = (stepsToday.toFloat() / stepGoal.coerceAtLeast(1)).coerceIn(0f, 1f),
                            caloriesProgress = (calToday.toFloat() / calGoal.coerceAtLeast(1)).coerceIn(0f, 1f),
                            distanceProgress = (distToday.toFloat() / distGoal.coerceAtLeast(1)).coerceIn(0f, 1f),
                            modifier = Modifier.size(96.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("Today's activity", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "$stepsToday / $stepGoal steps",
                                style = MaterialTheme.typography.bodyMedium,
                                color = com.kschulz.aro.ui.history.StepCyan,
                            )
                            Text(
                                text = "$calToday / $calGoal kcal",
                                style = MaterialTheme.typography.bodySmall,
                                color = com.kschulz.aro.ui.history.CalorieCrimson,
                            )
                            Text(
                                text = "$distToday / $distGoal m",
                                style = MaterialTheme.typography.bodySmall,
                                color = com.kschulz.aro.ui.history.DistanceGreen,
                            )
                        }
                    }
                    InfoBadgeButton(
                        onClick = { infoTopic = MetricInfoTopic.ACTIVITY },
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                    )
                }
            }

            val activeRingName = boundRing?.displayName?.ifBlank { "this ring" } ?: "this ring"
            val unavailableForRing = "Unavailable for $activeRingName"

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                val measuringHr = measurement.active && measurement.type == RingPayloads.MEASURE_TYPE_HEART_RATE
                val measuringBp = measurement.active && measurement.type == RingPayloads.MEASURE_TYPE_BLOOD_PRESSURE
                val hrPulseNow = when {
                    measuringHr && measurement.livePulse > 0 -> measurement.livePulse
                    liveHr > 0 -> liveHr
                    else -> 0
                }
                val hrDisplay = when {
                    hrPulseNow > 0 -> "$hrPulseNow bpm"
                    measuringHr -> "Measuring..."
                    latestHr != null -> "${latestHr!!.bpm} bpm"
                    !featureSupport.heartRate -> "Unavailable"
                    else -> "No reading"
                }
                val hrSubtitle = when {
                    measuringHr -> "Live • ${measurement.secondsRemaining}s left"
                    liveHr > 0 -> "Live sensor"
                    else -> latestHr?.let { "Last recorded" }
                }
                MetricTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Filled.Favorite,
                    title = "Heart rate",
                    value = hrDisplay,
                    subtitle = hrSubtitle,
                    live = measuringHr || liveHr > 0,
                    available = featureSupport.heartRate,
                    unavailableNote = unavailableForRing,
                    actionLabel = if (measurement.active) null else "Measure",
                    onAction = { viewModel.startHrMeasurement() },
                    onInfo = { infoTopic = MetricInfoTopic.HEART_RATE },
                    onClick = { onOpenHistory(com.kschulz.aro.ui.history.HistoryMetric.HEART_RATE) },
                )

                val bpDisplay = when {
                    measuringBp && measurement.liveSbp > 0 && measurement.liveDbp > 0 ->
                        "${measurement.liveSbp}/${measurement.liveDbp} mmHg"
                    measuringBp -> "Measuring..."
                    bp != null -> "${bp!!.sbp}/${bp!!.dbp} mmHg"
                    !featureSupport.bloodPressure -> "Unavailable"
                    else -> "None"
                }
                val bpSubtitle = when {
                    measuringBp && measurement.livePulse > 0 ->
                        "Live • ${measurement.livePulse} bpm • ${measurement.secondsRemaining}s"
                    measuringBp -> "Live • ${measurement.secondsRemaining}s left"
                    else -> bp?.let {
                        val src = if (it.source == BpSource.MANUAL) "Manual" else "Auto"
                        "$src • ${bpCategoryLabel(it.sbp, it.dbp)}"
                    }
                }
                MetricTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Filled.Bloodtype,
                    title = "Blood pressure",
                    value = bpDisplay,
                    subtitle = bpSubtitle,
                    live = measuringBp,
                    available = featureSupport.bloodPressure,
                    unavailableNote = unavailableForRing,
                    actionLabel = if (measurement.active) null else "Measure",
                    onAction = { viewModel.startBpMeasurement() },
                    onInfo = { infoTopic = MetricInfoTopic.BLOOD_PRESSURE },
                    onClick = { onOpenHistory(com.kschulz.aro.ui.history.HistoryMetric.BLOOD_PRESSURE) },
                )
            }

            val measuringSpo2 = measurement.active && measurement.type == RingPayloads.MEASURE_TYPE_SPO2
            MetricTile(
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Filled.Bloodtype,
                title = "Blood oxygen (SpO2)",
                value = when {
                    measuringSpo2 && measurement.liveSpo2 > 0 -> "${measurement.liveSpo2}%"
                    measuringSpo2 -> "Measuring..."
                    spo2 != null -> "${spo2!!.percent}%"
                    !featureSupport.spo2 -> "Unavailable"
                    else -> "No reading"
                },
                subtitle = when {
                    measuringSpo2 -> "Live • ${measurement.secondsRemaining}s left"
                    else -> spo2?.let {
                        when {
                            it.percent >= 95 -> "Normal"
                            it.percent >= 90 -> "Slightly low"
                            else -> "Low"
                        }
                    } ?: "Tap Measure to read SpO2 from ring"
                },
                live = measuringSpo2,
                available = featureSupport.spo2,
                unavailableNote = unavailableForRing,
                actionLabel = if (measurement.active) null else "Measure",
                onAction = { viewModel.startSpo2Measurement() },
                onInfo = { infoTopic = MetricInfoTopic.SPO2 },
                onClick = { onOpenHistory(com.kschulz.aro.ui.history.HistoryMetric.SPO2) },
            )

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                MetricTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Filled.FitnessCenter,
                    title = "Steps today",
                    value = today?.let { "${it.steps} steps" }
                        ?: if (!featureSupport.steps) "Unavailable" else "No data",
                    subtitle = today?.let { "${it.calories} kcal • ${it.distanceMeters} m (goal $stepGoal)" },
                    available = featureSupport.steps,
                    unavailableNote = unavailableForRing,
                    onInfo = { infoTopic = MetricInfoTopic.ACTIVITY },
                    onClick = { onOpenHistory(com.kschulz.aro.ui.history.HistoryMetric.STEPS) },
                )
                val displaySleepSessions = if (latestDaySleepSessions.isNotEmpty()) {
                    latestDaySleepSessions
                } else {
                    listOfNotNull(sleep)
                }
                // cursor 0 = daily total across all periods; 1..N = individual sleep periods
                var sleepCursor by remember(displaySleepSessions) { androidx.compose.runtime.mutableIntStateOf(0) }
                val safeSleepCursor = sleepCursor.coerceIn(0, displaySleepSessions.size)
                val focusedPeriod = if (safeSleepCursor > 0) displaySleepSessions[safeSleepCursor - 1] else null
                val totalSleepMin = displaySleepSessions.sumOf { sleepDurationMin(it) }
                val tileTitle = when {
                    displaySleepSessions.size <= 1 -> "Last night"
                    focusedPeriod != null -> "Sleep (${safeSleepCursor}/${displaySleepSessions.size})"
                    else -> "Sleep (${displaySleepSessions.size} periods)"
                }
                val tileValue = when {
                    !featureSupport.sleep -> "Unavailable"
                    displaySleepSessions.isEmpty() -> "No data"
                    focusedPeriod != null -> {
                        val min = sleepDurationMin(focusedPeriod)
                        "${min / 60}h ${min % 60}m"
                    }
                    else -> "${totalSleepMin / 60}h ${totalSleepMin % 60}m"
                }
                val tileSubtitle = when {
                    focusedPeriod != null ->
                        "${formatSleepTime(focusedPeriod.startEpoch)}–${formatSleepTime(focusedPeriod.endEpoch)}" +
                            (if (focusedPeriod.isNap) " • Nap" else "")
                    displaySleepSessions.size > 1 ->
                        "Total" + (activeProfile?.let { " • Goal ${it.goalSleepMinutes / 60}h" } ?: "")
                    else -> activeProfile?.let { "Goal ${it.goalSleepMinutes / 60}h" }
                }
                MetricTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Filled.Bedtime,
                    title = tileTitle,
                    value = tileValue,
                    subtitle = tileSubtitle,
                    available = featureSupport.sleep,
                    unavailableNote = unavailableForRing,
                    onInfo = { infoTopic = MetricInfoTopic.SLEEP },
                    onClick = { onOpenHistory(com.kschulz.aro.ui.history.HistoryMetric.SLEEP) },
                    footer = if (displaySleepSessions.size > 1) {
                        {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                androidx.compose.material3.IconButton(
                                    onClick = {
                                        sleepCursor = if (safeSleepCursor <= 0) displaySleepSessions.size else safeSleepCursor - 1
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                        contentDescription = "Previous sleep period",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Text(
                                    text = if (safeSleepCursor == 0) "All" else "${safeSleepCursor}/${displaySleepSessions.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                androidx.compose.material3.IconButton(
                                    onClick = {
                                        sleepCursor = if (safeSleepCursor >= displaySleepSessions.size) 0 else safeSleepCursor + 1
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = "Next sleep period",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        null
                    },
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                MetricTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Filled.Favorite,
                    title = "Stress",
                    value = stress?.let { "${it.score}/100" }
                        ?: if (!featureSupport.stress) "Unavailable" else "No data",
                    subtitle = stress?.let {
                        when {
                            it.score < 30 -> "Relaxed"
                            it.score < 60 -> "Normal"
                            it.score < 80 -> "Moderate"
                            else -> "High"
                        }
                    } ?: "Derived from HR",
                    available = featureSupport.stress,
                    unavailableNote = unavailableForRing,
                    onInfo = { infoTopic = MetricInfoTopic.STRESS },
                    onClick = { onOpenHistory(com.kschulz.aro.ui.history.HistoryMetric.STRESS) },
                )
                MetricTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Filled.Bloodtype,
                    title = "Temperature",
                    value = temperature?.let { "%.1f °C".format(it.bodyCelsius) }
                        ?: if (!featureSupport.temperature) "Unavailable" else "No reading",
                    subtitle = temperature?.let { "Skin %.1f °C".format(it.surfaceCelsius) }
                        ?: "Tap Measure to read",
                    available = featureSupport.temperature,
                    unavailableNote = unavailableForRing,
                    actionLabel = if (!measurement.active) "Measure" else null,
                    onAction = { viewModel.startTemperatureMeasurement() },
                    onInfo = { infoTopic = MetricInfoTopic.TEMPERATURE },
                    onClick = { onOpenHistory(com.kschulz.aro.ui.history.HistoryMetric.TEMPERATURE) },
                )
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onOpenHistory(com.kschulz.aro.ui.history.HistoryMetric.BODY_BATTERY) },
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Body battery", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Derived wellness score, not a vital.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (batteryPoints.isNotEmpty()) {
                                val latest = batteryPoints.last()
                                Text(
                                    "${latest.score}/100",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = com.kschulz.aro.ui.history.BodyBatteryBlue,
                                )
                            }
                            InfoBadgeButton(onClick = { infoTopic = MetricInfoTopic.BODY_BATTERY })
                        }
                    }
                    if (batteryPoints.isEmpty()) {
                        Text(
                            "No data yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else {
                        val latest = batteryPoints.last()
                        LinearProgressIndicator(
                            progress = { latest.score / 100f },
                            color = com.kschulz.aro.ui.history.BodyBatteryBlue,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp),
                        )
                    }
                }
            }
        }

        PullToRefreshContainer(
            state = pullRefreshState,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@Composable
private fun LiveMeasurementCard(
    state: LiveMeasurementState,
    onFinishEarly: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
) {
    val isBp = state.type == RingPayloads.MEASURE_TYPE_BLOOD_PRESSURE
    val isSpo2 = state.type == RingPayloads.MEASURE_TYPE_SPO2
    val pulseTransition = rememberInfiniteTransition(label = "liveDot")
    val liveDotAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "liveDotAlpha",
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (state.wearingError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            },
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (state.active) {
                        Icon(
                            imageVector = Icons.Filled.FiberManualRecord,
                            contentDescription = "Live",
                            tint = MaterialTheme.colorScheme.error.copy(alpha = liveDotAlpha),
                            modifier = Modifier.size(12.dp),
                        )
                    }
                    Text(
                        text = when {
                            isBp -> "Blood Pressure"
                            isSpo2 -> "Blood Oxygen (SpO2)"
                            else -> "Heart Rate"
                        } + when {
                            state.active && state.signalLocked -> " • LIVE"
                            state.active -> " • Acquiring"
                            else -> ""
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (state.active && state.signalLocked) {
                    Text(
                        text = "${state.secondsRemaining}s",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            if (state.active) {
                if (state.signalLocked) {
                    LinearProgressIndicator(
                        progress = { (15 - state.secondsRemaining).coerceIn(0, 15) / 15f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            val liveReadout = when {
                isBp -> {
                    if (state.liveSbp > 0 && state.liveDbp > 0) {
                        "${state.liveSbp}/${state.liveDbp} mmHg" +
                            (if (state.livePulse > 0) "  •  ${state.livePulse} bpm" else "")
                    } else if (state.livePulse > 0) {
                        "Pulse ${state.livePulse} bpm — estimating BP..."
                    } else {
                        "Acquiring PPG signal..."
                    }
                }
                isSpo2 -> {
                    if (state.liveSpo2 > 0) "${state.liveSpo2}%" else "Acquiring SpO2 signal..."
                }
                else -> {
                    if (state.livePulse > 0) "${state.livePulse} bpm" else "Acquiring PPG signal..."
                }
            }

            if (state.active || state.liveSbp > 0 || state.livePulse > 0 || state.liveSpo2 > 0) {
                Text(
                    text = liveReadout,
                    style = MaterialTheme.typography.headlineMedium,
                )
            }

            if (state.liveSamples.size >= 2) {
                val strokeColor = MaterialTheme.colorScheme.primary
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    val values = state.liveSamples
                    val minV = (values.minOrNull() ?: 0) - 3
                    val maxV = (values.maxOrNull() ?: 100) + 3
                    val span = (maxV - minV).coerceAtLeast(1).toFloat()
                    val stepX = size.width / (values.size - 1).coerceAtLeast(1)
                    val path = androidx.compose.ui.graphics.Path()
                    values.forEachIndexed { idx, v ->
                        val x = idx * stepX
                        val y = size.height - ((v - minV) / span) * size.height
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = strokeColor,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                            width = 2.5.dp.toPx(),
                            cap = androidx.compose.ui.graphics.StrokeCap.Round,
                        ),
                    )
                    val lastX = (values.size - 1) * stepX
                    val lastY = size.height - ((values.last() - minV) / span) * size.height
                    drawCircle(
                        color = strokeColor,
                        radius = 4.dp.toPx(),
                        center = androidx.compose.ui.geometry.Offset(lastX, lastY),
                    )
                }
            }

            state.statusMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (state.active) {
                    if (state.signalLocked) {
                        TextButton(onClick = onFinishEarly) {
                            Text("Save & Stop")
                        }
                    }
                    TextButton(onClick = onStop) {
                        Text("Cancel")
                    }
                } else {
                    TextButton(onClick = onRetry) {
                        Text("Measure again")
                    }
                    TextButton(onClick = onStop) {
                        Text("Dismiss")
                    }
                }
            }
        }
    }
}

private fun bpCategoryLabel(sbp: Int, dbp: Int): String = when {
    sbp >= 140 || dbp >= 90 -> "High (Stage 2)"
    sbp >= 130 || dbp >= 80 -> "High (Stage 1)"
    sbp in 120..129 && dbp < 80 -> "Elevated"
    sbp < 90 || dbp < 60 -> "Low"
    else -> "Normal"
}

private fun sleepDurationMin(s: SleepSession): Int =
    ((s.endEpoch - s.startEpoch) / 60_000L).toInt()

private val HomeTimeFmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.US)

private fun formatSleepTime(epochMs: Long): String =
    runCatching {
        java.time.Instant.ofEpochMilli(epochMs)
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalTime()
            .format(HomeTimeFmt)
    }.getOrDefault("")

@Composable
private fun InfoBadgeButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.material3.IconButton(
        onClick = onClick,
        modifier = modifier.size(28.dp),
    ) {
        Icon(
            imageVector = androidx.compose.material.icons.Icons.Outlined.Info,
            contentDescription = "About this metric",
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MetricTile(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    title: String,
    value: String,
    subtitle: String? = null,
    live: Boolean = false,
    available: Boolean = true,
    unavailableNote: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onInfo: (() -> Unit)? = null,
    onClick: () -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
) {
    val contentAlpha = if (available) 1f else 0.55f
    val cardColors = if (available) {
        CardDefaults.cardColors()
    } else {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        )
    }

    Card(
        modifier = modifier,
        colors = cardColors,
        onClick = onClick,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = contentAlpha),
                    )
                    if (live && available) {
                        Icon(
                            Icons.Filled.FiberManualRecord,
                            contentDescription = "Live",
                            modifier = Modifier.padding(start = 4.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (available && actionLabel != null && onAction != null) {
                        TextButton(onClick = onAction) {
                            Text(actionLabel)
                        }
                    }
                    if (onInfo != null) {
                        InfoBadgeButton(onClick = onInfo)
                    }
                }
            }
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
            )
            Text(
                value,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
            )
            val resolvedSubtitle = if (!available && unavailableNote != null) {
                unavailableNote
            } else {
                subtitle
            }
            if (resolvedSubtitle != null) {
                Text(
                    text = resolvedSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (available) 1f else 0.75f),
                )
            }
            footer?.invoke()
        }
    }
}
