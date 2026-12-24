package com.example.smartglassescompanion

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val GUIDE_PAGE_COUNT = 3

private fun Context.hasPerm(permission: String): Boolean =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

@Composable
internal fun FirstRunGuide(
    glassesReady: Boolean,
    glassesStatus: String,
    onPermissionsReady: () -> Unit,
    onReconnectGlasses: () -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = 0) { GUIDE_PAGE_COUNT }

    var micGranted by remember { mutableStateOf(context.hasPerm(Manifest.permission.RECORD_AUDIO)) }
    var btGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                context.hasPerm(Manifest.permission.BLUETOOTH_CONNECT)
        )
    }
    var notifGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                context.hasPerm(Manifest.permission.POST_NOTIFICATIONS)
        )
    }
    var permissionRequestedOnce by remember { mutableStateOf(false) }
    var openedBtSettings by remember { mutableStateOf(false) }
    var reconnectTick by remember { mutableIntStateOf(0) }

    val requiredPermissionsGranted = micGranted && btGranted
    val isConnecting = !glassesReady &&
        (glassesStatus.contains("연결 중") || glassesStatus.contains("탐색 중"))

    fun refreshPermissions() {
        micGranted = context.hasPerm(Manifest.permission.RECORD_AUDIO)
        btGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.hasPerm(Manifest.permission.BLUETOOTH_CONNECT)
        notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.hasPerm(Manifest.permission.POST_NOTIFICATIONS)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionRequestedOnce = true
        refreshPermissions()
        if (micGranted && btGranted) {
            onPermissionsReady()
            scope.launch {
                delay(220)
                pager.animateScrollToPage(1)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshPermissions()
                if (openedBtSettings && micGranted && btGranted && !glassesReady) {
                    openedBtSettings = false
                    reconnectTick += 1
                    onReconnectGlasses()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(pager.currentPage, requiredPermissionsGranted) {
        if (pager.currentPage == 1 && requiredPermissionsGranted && !glassesReady) {
            onPermissionsReady()
        }
    }

    BackHandler(enabled = pager.currentPage > 0) {
        scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
    }

    SsudamTheme {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(SsudamColors.CaregiverBg)
                .safeDrawingPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SsudamWordmark()
                Text(
                    text = "건너뛰기",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SsudamColors.TextMuted,
                    modifier = Modifier
                        .clip(SsudamShapes.Tag)
                        .clickable(onClick = onFinish)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }

            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f),
                pageSpacing = 14.dp,
            ) { page ->
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = RoundedCornerShape(24.dp),
                    color = SsudamColors.CardSurface,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 22.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        when (page) {
                            0 -> PermissionOnboardingStep(
                                micGranted = micGranted,
                                btGranted = btGranted,
                                notifGranted = notifGranted,
                                showSettingsHint = permissionRequestedOnce && !requiredPermissionsGranted,
                                onOpenAppSettings = {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null),
                                        )
                                    )
                                },
                            )
                            1 -> GlassesConnectOnboardingStep(
                                ready = glassesReady,
                                connecting = isConnecting,
                                permissionsReady = requiredPermissionsGranted,
                                onOpenBluetoothSettings = {
                                    openedBtSettings = true
                                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                },
                                onRetryConnect = {
                                    if (!requiredPermissionsGranted) {
                                        scope.launch { pager.animateScrollToPage(0) }
                                    } else {
                                        reconnectTick += 1
                                        onReconnectGlasses()
                                    }
                                },
                            )
                            else -> ReadyToTalkOnboardingStep()
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(GUIDE_PAGE_COUNT) { idx ->
                        val selected = idx == pager.currentPage
                        val dotColor by animateColorAsState(
                            targetValue = if (selected) SsudamColors.SagePrimary else Color(0xFFD5DAD6),
                            animationSpec = tween(180),
                            label = "guideDotColor",
                        )
                        Box(
                            modifier = Modifier
                                .size(width = if (selected) 22.dp else 7.dp, height = 7.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                    }
                }
            }

            val primaryLabel = when (pager.currentPage) {
                0 -> if (requiredPermissionsGranted) "다음으로" else "권한 허용하기"
                1 -> if (glassesReady) "다음으로" else "나중에 연결하고 계속하기"
                else -> "쓰담 시작하기"
            }
            val primaryIsSubtle = pager.currentPage == 1 && !glassesReady

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (primaryIsSubtle) SsudamColors.CardSurface else SsudamColors.SagePrimary,
                border = if (primaryIsSubtle) BorderStroke(1.dp, SsudamColors.CardBorder) else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable {
                        when (pager.currentPage) {
                            0 -> {
                                if (requiredPermissionsGranted) {
                                    onPermissionsReady()
                                    scope.launch { pager.animateScrollToPage(1) }
                                } else {
                                    val toRequest = buildList {
                                        if (!micGranted) add(Manifest.permission.RECORD_AUDIO)
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !btGranted) {
                                            add(Manifest.permission.BLUETOOTH_CONNECT)
                                        }
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    }
                                    if (toRequest.isNotEmpty()) {
                                        permissionLauncher.launch(toRequest.toTypedArray())
                                    }
                                }
                            }
                            1 -> scope.launch { pager.animateScrollToPage(2) }
                            else -> onFinish()
                        }
                    },
            ) {
                Text(
                    text = primaryLabel,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (primaryIsSubtle) SsudamColors.TextSecondary else Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 15.dp),
                )
            }
        }
    }
}

@Composable
private fun PermissionOnboardingStep(
    micGranted: Boolean,
    btGranted: Boolean,
    notifGranted: Boolean,
    showSettingsHint: Boolean,
    onOpenAppSettings: () -> Unit,
) {
    val allRequired = micGranted && btGranted
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(148.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (allRequired) SsudamColors.SageTint else SsudamColors.CaregiverBg),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(if (allRequired) SsudamColors.SagePrimary else SsudamColors.CardSurface),
                contentAlignment = Alignment.Center,
            ) {
                if (allRequired) {
                    GuideCheckIcon(tint = Color.White, size = 26.dp)
                } else {
                    GuideMicIcon(tint = SsudamColors.SagePrimary, size = 26.dp)
                }
            }
            Text(
                text = if (allRequired) "필수 권한이 준비되었어요" else "마이크와 블루투스 권한이 필요해요",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (allRequired) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "쓰담 사용 준비",
            fontSize = 21.sp,
            fontWeight = FontWeight.ExtraBold,
            color = SsudamColors.TextPrimary,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "안경으로 대화를 나누기 위해 아래 권한을 허용해 주세요.",
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = SsudamColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PermissionCheckRow(
            title = "마이크",
            subtitle = "어르신 목소리를 듣고 대화해요",
            granted = micGranted,
            required = true,
            icon = { GuideMicIcon(tint = if (micGranted) SsudamColors.SagePrimary else SsudamColors.TextSecondary) },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PermissionCheckRow(
                title = "주변 기기",
                subtitle = "W610 스마트안경과 연결해요",
                granted = btGranted,
                required = true,
                icon = { GuideGlassesIcon(tint = if (btGranted) SsudamColors.SagePrimary else SsudamColors.TextSecondary) },
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionCheckRow(
                title = "알림",
                subtitle = "화면이 꺼져도 안경 대기를 유지해요",
                granted = notifGranted,
                required = false,
                icon = { GuideBellIcon(tint = if (notifGranted) SsudamColors.SagePrimary else SsudamColors.TextSecondary) },
            )
        }
    }

    if (showSettingsHint) {
        Text(
            text = "권한 창이 열리지 않나요? 앱 설정에서 직접 허용 ›",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = SsudamColors.SagePrimary,
            modifier = Modifier
                .clip(SsudamShapes.Tag)
                .clickable(onClick = onOpenAppSettings)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun PermissionCheckRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    required: Boolean,
    icon: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SsudamShapes.ItemCard,
        color = if (granted) SsudamColors.SageTint.copy(alpha = 0.55f) else SsudamColors.CaregiverBg,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(SsudamColors.CardSurface),
                contentAlignment = Alignment.Center,
            ) {
                icon()
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.TextPrimary,
                    )
                    Text(
                        text = if (required) "필수" else "선택",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (required) SsudamColors.SagePrimary else SsudamColors.TextMuted,
                    )
                }
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    color = SsudamColors.TextSecondary,
                )
            }
            if (granted) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GuideCheckIcon(tint = SsudamColors.SagePrimary, size = 14.dp)
                    Text(
                        text = "허용됨",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.SagePrimary,
                    )
                }
            } else {
                Text(
                    text = "미허용",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = SsudamColors.TextMuted,
                )
            }
        }
    }
}

@Composable
private fun GlassesConnectOnboardingStep(
    ready: Boolean,
    connecting: Boolean,
    permissionsReady: Boolean,
    onOpenBluetoothSettings: () -> Unit,
    onRetryConnect: () -> Unit,
) {
    val dotColor = when {
        ready -> SsudamColors.StatusConnected
        connecting -> SsudamColors.StatusPending
        else -> SsudamColors.StatusDisconnected
    }
    val statusBadgeLabel = when {
        ready -> "W610 연결됨"
        connecting -> "안경 찾는 중..."
        else -> "연결 대기 중"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(156.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (ready) SsudamColors.SageTint else SsudamColors.CaregiverBg),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GuideGlassesHero(
                tint = if (ready) SsudamColors.SagePrimary else SsudamColors.GlassesFrame,
                connected = ready,
            )
            Surface(
                shape = SsudamShapes.Capsule,
                color = SsudamColors.CardSurface,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = statusBadgeLabel,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (ready) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                    )
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = if (ready) "안경이 연결되었어요" else "스마트안경을 연결해 주세요",
            fontSize = 21.sp,
            fontWeight = FontWeight.ExtraBold,
            color = SsudamColors.TextPrimary,
            textAlign = TextAlign.Center,
        )
        Text(
            text = if (ready) {
                "이제 안경 스피커와 마이크로 쓰담과 바로 대화할 수 있어요."
            } else {
                "안경 전원을 켠 뒤 블루투스 설정에서 W610을 연결하고 돌아와 주세요."
            },
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = SsudamColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }

    if (!ready) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(SsudamShapes.ItemCard)
                .background(SsudamColors.CaregiverBg)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StepGuideLine(number = "1", text = "안경 전원을 켜고 페어링 상태를 확인해요")
            StepGuideLine(number = "2", text = "아래 버튼으로 블루투스 설정에서 W610을 선택해요")
            StepGuideLine(number = "3", text = "쓰담으로 돌아오면 자동으로 연결을 확인해요")
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = SsudamShapes.SecondaryButton,
                color = SsudamColors.SagePrimary,
                modifier = Modifier
                    .weight(1.2f)
                    .clip(SsudamShapes.SecondaryButton)
                    .clickable(onClick = onOpenBluetoothSettings),
            ) {
                Text(
                    text = "블루투스 설정 열기",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
            Surface(
                shape = SsudamShapes.SecondaryButton,
                color = SsudamColors.SageTint,
                modifier = Modifier
                    .weight(1f)
                    .clip(SsudamShapes.SecondaryButton)
                    .clickable(onClick = onRetryConnect),
            ) {
                Text(
                    text = if (permissionsReady) "연결 다시 확인" else "권한 먼저 허용",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = SsudamColors.SagePrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun StepGuideLine(number: String, text: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(SsudamColors.SageTint),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = SsudamColors.SagePrimary,
            )
        }
        Text(
            text = text,
            fontSize = 13.5.sp,
            color = SsudamColors.TextPrimary,
        )
    }
}

@Composable
private fun ReadyToTalkOnboardingStep() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(156.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(SsudamColors.CaregiverBg),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SsudamAvatarBadge(size = 64.dp)
            Surface(
                shape = SsudamShapes.Capsule,
                color = SsudamColors.CardSurface,
            ) {
                Text(
                    text = "\"안녕하세요, 오늘 하루는 어떠셨어요?\"",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SsudamColors.TextPrimary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "이제 쓰담과 대화할 수 있어요",
            fontSize = 21.sp,
            fontWeight = FontWeight.ExtraBold,
            color = SsudamColors.TextPrimary,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "어르신의 하루를 안경 대화와 보호자 화면으로 이어드려요.",
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = SsudamColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ReadySummaryRow(
            title = "안경으로 편하게 대화",
            subtitle = "안경 뒤 버튼이나 화면의 '대화 시작'을 누르고 말씀해 주세요",
        )
        ReadySummaryRow(
            title = "보호자 화면에서 한눈에 관리",
            subtitle = "오른쪽 위 '보호자'에서 가족 메모, 루틴, 지난 이야기를 챙겨요",
        )
    }
    Spacer(modifier = Modifier.height(4.dp))
}

@Composable
private fun ReadySummaryRow(title: String, subtitle: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SsudamShapes.ItemCard,
        color = SsudamColors.CaregiverBg,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                color = SsudamColors.TextPrimary,
            )
            Text(
                text = subtitle,
                fontSize = 13.sp,
                lineHeight = 18.5.sp,
                color = SsudamColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun GuideMicIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.10f
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.35f, h * 0.12f),
            size = Size(w * 0.30f, h * 0.46f),
            cornerRadius = CornerRadius(w * 0.15f, w * 0.15f),
            style = Stroke(width = stroke),
        )
        val arc = Path().apply {
            moveTo(w * 0.22f, h * 0.48f)
            cubicTo(w * 0.22f, h * 0.76f, w * 0.78f, h * 0.76f, w * 0.78f, h * 0.48f)
        }
        drawPath(arc, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawLine(tint, Offset(w * 0.50f, h * 0.70f), Offset(w * 0.50f, h * 0.86f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.34f, h * 0.86f), Offset(w * 0.66f, h * 0.86f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun GuideGlassesIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.10f
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.08f, h * 0.34f),
            size = Size(w * 0.36f, h * 0.34f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = Stroke(width = stroke),
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.56f, h * 0.34f),
            size = Size(w * 0.36f, h * 0.34f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = Stroke(width = stroke),
        )
        drawLine(tint, Offset(w * 0.44f, h * 0.48f), Offset(w * 0.56f, h * 0.48f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun GuideBellIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.10f
        val bell = Path().apply {
            moveTo(w * 0.24f, h * 0.68f)
            lineTo(w * 0.28f, h * 0.42f)
            cubicTo(w * 0.28f, h * 0.22f, w * 0.72f, h * 0.22f, w * 0.72f, h * 0.42f)
            lineTo(w * 0.76f, h * 0.68f)
            close()
        }
        drawPath(bell, color = tint, style = Stroke(width = stroke, join = StrokeJoin.Round))
        drawLine(tint, Offset(w * 0.42f, h * 0.80f), Offset(w * 0.58f, h * 0.80f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun GuideCheckIcon(tint: Color, size: Dp = 16.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.14f
        val path = Path().apply {
            moveTo(w * 0.18f, h * 0.52f)
            lineTo(w * 0.42f, h * 0.76f)
            lineTo(w * 0.84f, h * 0.26f)
        }
        drawPath(path, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun GuideGlassesHero(tint: Color, connected: Boolean) {
    Box(
        modifier = Modifier
            .size(width = 112.dp, height = 56.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val stroke = 3.2.dp.toPx()
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.08f, h * 0.22f),
                size = Size(w * 0.36f, h * 0.56f),
                cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx()),
                style = Stroke(width = stroke),
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.56f, h * 0.22f),
                size = Size(w * 0.36f, h * 0.56f),
                cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx()),
                style = Stroke(width = stroke),
            )
            drawLine(
                color = tint,
                start = Offset(w * 0.44f, h * 0.46f),
                end = Offset(w * 0.56f, h * 0.46f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            if (connected) {
                drawCircle(
                    color = SsudamColors.StatusConnected,
                    radius = 6.dp.toPx(),
                    center = Offset(w * 0.88f, h * 0.22f),
                )
            }
        }
    }
}
