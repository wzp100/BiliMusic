package com.hanversion.bilimusic.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hanversion.bilimusic.android.data.Country
import com.hanversion.bilimusic.android.ui.viewmodel.LoginViewModel
import com.hanversion.bilimusic.android.ui.viewmodel.LoginViewModel.Action
import com.hanversion.bilimusic.android.ui.viewmodel.LoginViewModel.Mode
import com.hanversion.bilimusic.android.ui.viewmodel.LoginViewModel.QrPhase

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginSheet(
    onDismiss: () -> Unit,
    onSuccess: () -> Unit,
    viewModel: LoginViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var tel by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var country by remember { mutableStateOf(Country(1, "中国大陆", "86")) }
    var menu by remember { mutableStateOf(false) }
    val mode = if (state.verifyingPhone) Mode.SMS else state.mode

    DisposableEffect(viewModel) {
        viewModel.start()
        onDispose { viewModel.cancel() }
    }
    LaunchedEffect(state.succeeded) { if (state.succeeded) onSuccess() }
    LaunchedEffect(state.smsSent, state.verification) { code = "" }

    val page = state.webPage
    if (page != null) {
        PassportDialog(page, state, viewModel::closeWeb, viewModel::checkWeb)
        return
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        val focus = LocalFocusManager.current
        val login = {
            focus.clearFocus()
            if (mode == Mode.PASSWORD) viewModel.loginWithPassword(username, password)
            else viewModel.loginWithSms(tel, country.id, code)
        }
        val scroll = rememberScrollState()
        LaunchedEffect(state.mode) { scroll.scrollTo(0) }
        Column(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(scroll)
                .padding(horizontal = 20.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (state.verification == null) "登录 Bilibili" else "手机验证",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                )
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "关闭") }
            }
            if (state.verification == null) TabRow(selectedTabIndex = state.mode.ordinal) {
                Mode.entries.forEach { mode ->
                    Tab(
                        selected = state.mode == mode,
                        enabled = !state.submitting,
                        onClick = {
                            focus.clearFocus()
                            showPassword = false
                            viewModel.setMode(mode)
                        },
                        text = { Text(mode.label) },
                    )
                }
            }
            if (state.verifyingPhone) {
                Text("向此账号已绑定的手机发送验证码。需要绑定新号码时，请打开 B 站验证页。")
            }
            if (!state.retryCheck && (state.verification == null || state.verifyingPhone)) when (mode) {
                Mode.QR -> QrLoginContent(state, viewModel::refreshQr)
                Mode.PASSWORD -> {
                    OutlinedTextField(
                        value = username, onValueChange = { username = it },
                        enabled = !state.submitting, label = { Text("手机号或邮箱") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = password, onValueChange = { password = it },
                        enabled = !state.submitting, label = { Text("密码") }, singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { login() }),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                if (showPassword) Icon(Icons.Rounded.VisibilityOff, "隐藏密码")
                                else Icon(Icons.Rounded.Visibility, "显示密码")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Mode.SMS -> {
                    if (!state.verifyingPhone) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            OutlinedButton(onClick = { menu = true }, enabled = !state.submitting) {
                                Text("+${country.code} ▾")
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                state.countries.ifEmpty { listOf(country) }.forEach { item ->
                                    DropdownMenuItem(
                                        text = { Text("${item.name} +${item.code}") },
                                        onClick = {
                                            if (country.id != item.id) {
                                                viewModel.phoneChanged()
                                                country = item
                                            }
                                            menu = false
                                        },
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = tel,
                            onValueChange = { raw ->
                                val digits = if (raw.trim().startsWith("+${country.code}")) {
                                    raw.trim().removePrefix("+${country.code}")
                                } else raw
                                val number = digits.filter { it in '0'..'9' }.take(15)
                                if (number != tel) viewModel.phoneChanged()
                                tel = number
                            },
                            label = { Text("手机号") }, enabled = !state.submitting,
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = code, onValueChange = { code = it.filter { c -> c in '0'..'9' }.take(8) },
                            label = { Text("短信验证码") }, singleLine = true, enabled = !state.submitting,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { if (state.smsSent) login() else focus.clearFocus() }),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                focus.clearFocus()
                                viewModel.sendSms(tel, country.id)
                            },
                            enabled = !state.submitting && state.smsCooldown == 0,
                        ) {
                            Text(when {
                                state.action == Action.SEND -> "发送中…"
                                state.smsCooldown > 0 -> "${state.smsCooldown} 秒后重发"
                                state.smsSent -> "重新发送"
                                else -> "获取验证码"
                            })
                        }
                    }
                }
            }
            if (state.captchaLoading) Text("正在加载人机验证…")
            if (state.message.isNotEmpty()) {
                Text(
                    text = state.message, style = MaterialTheme.typography.bodyMedium,
                    color = if (state.messageIsInfo) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            when {
                state.action == Action.CHECK -> Text("正在确认登录…")
                state.retryCheck -> Button(onClick = viewModel::checkLogin, modifier = Modifier.fillMaxWidth()) {
                    Text("重新检查登录状态")
                }
                mode != Mode.QR && (state.verification == null || state.verifyingPhone) -> Button(
                    onClick = login,
                    enabled = !state.submitting && (mode == Mode.PASSWORD || state.smsSent),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(when {
                    state.action == Action.LOGIN -> "登录中…"
                    state.verifyingPhone -> "验证并登录"
                    else -> "登录"
                }) }
            }
            if (state.verification != null || state.retryCheck) {
                OutlinedButton(
                    onClick = { viewModel.openWeb(state.verification) },
                    enabled = !state.submitting, modifier = Modifier.fillMaxWidth(),
                ) { Text(if (state.verification == null) "B 站网页登录" else "打开 B 站验证页") }
                TextButton(
                    onClick = viewModel::restart, enabled = !state.submitting, modifier = Modifier.fillMaxWidth(),
                ) { Text("返回重新登录") }
            } else {
                TextButton(
                    onClick = { focus.clearFocus(); viewModel.openWeb() },
                    enabled = !state.submitting, modifier = Modifier.fillMaxWidth(),
                ) { Text("B 站网页登录") }
            }
        }
    }

    state.captcha?.let { captcha ->
        GeetestDialog(
            challenge = captcha,
            onSuccess = { challenge, validate, seccode ->
                viewModel.finishCaptcha(challenge, validate, seccode, username, password, tel, country.id)
            },
            onFailed = viewModel::dismissCaptcha,
            onClose = { viewModel.dismissCaptcha() },
        )
    }
}

@Composable
private fun QrLoginContent(state: LoginViewModel.UiState, onRefresh: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (state.qrPhase == QrPhase.LOADING) CircularProgressIndicator()
        if (state.qrUrl.isNotEmpty()) {
            Text(if (state.qrPhase == QrPhase.SCANNED) "已扫码，请在手机上确认登录" else "请使用 Bilibili 客户端扫码")
            QrCodeImage(content = state.qrUrl, size = 230.dp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state.qrUrl.isNotEmpty()) {
                Text(
                    "二维码将在 ${state.qrSecondsLeft / 60}:${"%02d".format(state.qrSecondsLeft % 60)} 后自动刷新",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (state.qrPhase == QrPhase.FAILED) Text("重新获取二维码")
            IconButton(onClick = onRefresh, enabled = !state.submitting) {
                Icon(Icons.Rounded.Refresh, contentDescription = "立即刷新")
            }
        }
    }
}
