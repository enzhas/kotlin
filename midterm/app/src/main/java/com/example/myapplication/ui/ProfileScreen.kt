package com.example.myapplication.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.myapplication.BuildConfig
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.myapplication.viewmodel.ShopUiState
import com.example.myapplication.viewmodel.ShopViewModel

@Composable
fun ProfileScreen(
    state: ShopUiState, onAuthenticate: (Boolean, String, String, String) -> Unit,
    onLogout: () -> Unit, onRefresh: () -> Unit, onBack: () -> Unit, onOrders: () -> Unit
) {
    val context = LocalContext.current
    fun openSettings() {
        val intent = if (Build.VERSION.SDK_INT >= 26)
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))
        context.startActivity(intent)
    }
    var notifications by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    // Android 17 protects local servers separately from public internet access.
    val localBackend = android.net.Uri.parse(BuildConfig.BACKEND_URL).host in
        setOf("10.0.2.2", "localhost", "127.0.0.1")
    fun hasBackendPermission() = Build.VERSION.SDK_INT < 37 || !localBackend ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    var backendAllowed by remember { mutableStateOf(hasBackendPermission()) }
    val backendPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        backendAllowed = granted
        if (granted && state.signedIn) onRefresh()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifications = NotificationManagerCompat.from(context).areNotificationsEnabled()
                backendAllowed = hasBackendPermission()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    ShopPage("Профиль", onBack) {
        if (!backendAllowed) {
            Text("Доступ к локальному серверу", style = MaterialTheme.typography.headlineMedium)
            Text("Для входа и регистрации Android 17 требует разрешить доступ к backend на вашем компьютере. Это отдельное разрешение, даже когда интернет работает.")
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= 37) backendPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }, modifier = Modifier.fillMaxWidth().testTag("allow_local_backend")) { Text("Разрешить доступ") }
            TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${context.packageName}")))
            }) { Text("Открыть разрешения приложения") }
            Text("Backend должен быть запущен: python3 backend/server.py")
            if (state.signedIn) OutlinedButton(onClick = onLogout, enabled = !state.authLoading) { Text("Выйти") }
            return@ShopPage
        }
        if (!state.signedIn) {
            var register by rememberSaveable { mutableStateOf(false) }
            var email by rememberSaveable { mutableStateOf("") }
            // A password is deliberately not saved in instance state or preferences.
            var password by remember { mutableStateOf("") }
            var name by rememberSaveable { mutableStateOf("") }
            var attempted by rememberSaveable { mutableStateOf(false) }
            Text(if (register) "Создать аккаунт" else "Войти в аккаунт", style = MaterialTheme.typography.headlineMedium)
            Text("Гостю доступны каталог, избранное и корзина, в том числе офлайн. Вход открывает оформление и историю заказов.")
            if (register) OutlinedTextField(name, { name = it }, label = { Text("Ваше имя") }, singleLine = true,
                isError = attempted && name.trim().length !in 2..80, modifier = Modifier.fillMaxWidth().testTag("auth_name"))
            OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth().testTag("auth_email"))
            OutlinedTextField(password, { password = it }, label = { Text("Пароль (8–128 символов)") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = attempted && password.length !in 8..128, modifier = Modifier.fillMaxWidth().testTag("auth_password"))
            if (attempted && !ShopViewModel.validAccount(register, email, password, name))
                Text("Проверьте email, длину пароля и имя (2–80 символов).", color = MaterialTheme.colorScheme.error)
            if (state.authLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(onClick = { attempted = true; onAuthenticate(register, email, password, name) },
                enabled = !state.authLoading, modifier = Modifier.fillMaxWidth().testTag("auth_submit")) {
                Text(if (register) "Зарегистрироваться" else "Войти")
            }
            TextButton(onClick = { register = !register; attempted = false }, enabled = !state.authLoading) {
                Text(if (register) "Уже есть аккаунт? Войти" else "Нет аккаунта? Регистрация")
            }
        } else {
            Text("Вы вошли в аккаунт", style = MaterialTheme.typography.headlineMedium)
            if (state.profileLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.profile?.let { user ->
                Text(user.name, style = MaterialTheme.typography.titleLarge)
                Text(user.email)
                Text("Дата регистрации: " + java.text.DateFormat.getDateInstance().format(java.util.Date(user.createdAt)))
                Text("Данные получены с сервера", style = MaterialTheme.typography.bodySmall)
            }
            state.profileError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(onClick = onRefresh, enabled = !state.profileLoading) { Text("Обновить профиль") }
            Button(onClick = onOrders, modifier = Modifier.fillMaxWidth()) { Text("Мои заказы") }
            OutlinedButton(onClick = onLogout, enabled = !state.authLoading, modifier = Modifier.fillMaxWidth().testTag("logout")) { Text("Выйти") }
        }
        HorizontalDivider()
        Text("Уведомления о принятии заказа", style = MaterialTheme.typography.titleMedium)
        Text(if (notifications) "Разрешены. После принятия заказа сервером придёт уведомление." else "Выключены. Статус заказа всегда можно посмотреть в истории.")
        OutlinedButton(onClick = {
            if (Build.VERSION.SDK_INT >= 33 && !notifications) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else openSettings()
        }) { Text("Настроить уведомления") }
        TextButton(onClick = {
            openSettings()
        }) { Text("Открыть настройки Android") }
        Text("Корзина и избранное общие для этого устройства. История заказов доступна только владельцу аккаунта.", style = MaterialTheme.typography.bodySmall)
    }
}
