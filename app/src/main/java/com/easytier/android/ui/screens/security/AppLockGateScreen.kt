package com.easytier.android.ui.screens.security

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.easytier.android.R
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthFailure
import com.easytier.android.util.toUserMessage

/**
 * 全屏应用锁遮罩页：覆盖在主导航宿主之上，防止未解锁前暴露网络配置、节点拓扑、诊断日志或外部导入内容。
 */
@Composable
internal fun AppLockGateScreen(
    onUnlockSuccess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val activity = LocalActivity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val authenticator = LocalSecretAuthenticator.current
    val haptics = rememberHaptics()
    val currentOnUnlockSuccess by rememberUpdatedState(onUnlockSuccess)

    val promptTitle = stringResource(R.string.app_lock_gate_prompt_title)
    val promptSubtitle = stringResource(R.string.app_lock_gate_prompt_subtitle)

    var promptInFlight by remember { mutableStateOf(false) }
    var autoPromptArmed by remember { mutableStateOf(true) }
    var authFailure by remember { mutableStateOf<SecretAuthFailure?>(null) }

    fun triggerUnlockPrompt() {
        if (promptInFlight) return
        promptInFlight = true
        autoPromptArmed = false
        authFailure = null
        authenticator.authenticate(
            context = context,
            title = promptTitle,
            subtitle = promptSubtitle,
            onAuthenticated = {
                promptInFlight = false
                authFailure = null
                currentOnUnlockSuccess()
            },
            onCancelledOrFailed = { failure ->
                promptInFlight = false
                if (failure != SecretAuthFailure.UserCancelled) {
                    authFailure = failure
                    haptics.reject()
                }
            },
        )
    }

    // 拦截返回键，防止绕过应用锁
    BackHandler(enabled = true) {
        activity?.moveTaskToBack(true)
    }

    // 仅在界面进入 RESUMED 时自动拉起一次系统认证；退到后台再回来时重新允许自动拉起
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        if (autoPromptArmed) {
                            triggerUnlockPrompt()
                        }
                    }

                    Lifecycle.Event.ON_STOP -> {
                        promptInFlight = false
                        autoPromptArmed = true
                    }

                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(Unit) {
        if (autoPromptArmed && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            triggerUnlockPrompt()
        }
    }

    Surface(
        modifier =
            modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    // 消费所有触摸事件，阻止穿透至底层导航界面
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent()
                        }
                    }
                },
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBars)
                    .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AppIcons.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.app_lock_gate_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.app_lock_gate_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            val failureMessage = authFailure?.toUserMessage(resources)
            if (failureMessage != null) {
                Spacer(Modifier.height(20.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = AppIcons.GppMaybe,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(top = 1.dp).size(18.dp),
                        )
                        Text(
                            text = failureMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            Button(
                onClick = ::triggerUnlockPrompt,
            ) {
                Text(stringResource(R.string.app_lock_gate_unlock_button))
            }
        }
    }
}
