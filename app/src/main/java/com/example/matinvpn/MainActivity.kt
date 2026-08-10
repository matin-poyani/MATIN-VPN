package com.example.matinvpn

import Models.SubscriptionManager
import Models.VpnServer
import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.matinvpn.service.MyVpnService
import kotlinx.coroutines.launch
import kotlin.jvm.java

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    VpnScreen()
                }
            }
        }
    }
}

@Composable
fun VpnScreen() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    // لینک Raw گیت‌هاب خودتان را اینجا جایگزین کنید
    val githubRawUrl = "https://raw.githubusercontent.com/matin-poyani/VPNBACKEND/refs/heads/main/my-sub.txt"

    // متغیرهای وضعیت صفحه
    var isConnected by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var serversList by remember { mutableStateOf<List<VpnServer>>(emptyList()) }
    var selectedServer by remember { mutableStateOf<VpnServer?>(null) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startVpnService(context, selectedServer?.configLink)
            isConnected = true
        } else {
            Toast.makeText(context, "مجوز اتصال VPN تایید نشد.", Toast.LENGTH_SHORT).show()
        }
    }

    fun toggleVpn() {
        if (selectedServer == null && !isConnected) {
            Toast.makeText(context, "لطفاً اول یک سرور از لیست انتخاب کنید.", Toast.LENGTH_SHORT).show()
            return
        }

        if (isConnected) {
            stopVpnService(context)
            isConnected = false
        } else {
            val intent = VpnService.prepare(context)
            if (intent != null) {
                vpnPermissionLauncher.launch(intent)
            } else {
                startVpnService(context, selectedServer?.configLink)
                isConnected = true
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ۱. دکمه بروزرسانی لیست سرورها از گیت‌هاب
        Button(
            onClick = {
                isLoading = true
                coroutineScope.launch {
                    serversList = SubscriptionManager.fetchServers(githubRawUrl)
                    isLoading = false
                    if (serversList.isEmpty()) {
                        Toast.makeText(context, "سروری یافت نشد!", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("بروزرسانی لیست سرورها از گیت‌هاب")
        }

        Spacer(modifier = Modifier.height(16.dp))

        // ۲. نمایش وضعیت لودینگ یا لیست سرورها
        if (isLoading) {
            CircularProgressIndicator()
        } else {
            Text("سرورهای موجود: ${serversList.size}", fontWeight = FontWeight.Bold)

            // لیست قابل اسکرول سرورها
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                items(serversList) { server ->
                    val isSelected = (server == selectedServer)
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable { selectedServer = server },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) Color(0xFFE3F2FD) else Color(0xFFF5F5F5)
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .padding(16.dp)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = server.title,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) Color(0xFF1976D2) else Color.Black
                            )
                            if (isSelected) {
                                Text("✔ انتخاب‌شده", color = Color(0xFF1976D2))
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // ۳. وضعیت اتصال و دکمه اتصال اصلی
        Text(
            text = if (isConnected) "متصل به: ${selectedServer?.title}" else "قطع است",
            color = if (isConnected) Color(0xFF2E7D32) else Color.Gray,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp
        )

        Spacer(modifier = Modifier.height(8.dp))

        Button(
            onClick = { toggleVpn() },
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isConnected) Color(0xFFD32F2F) else Color(0xFF1976D2)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            Text(
                text = if (isConnected) "قطع اتصال" else "اتصال به VPN",
                fontSize = 18.sp
            )
        }
    }
}

private fun startVpnService(context: android.content.Context, configLink: String?) {
    val intent = Intent(context, MyVpnService::class.java).apply {
        putExtra("CONFIG_LINK", configLink)
    }
    context.startService(intent)
}

private fun stopVpnService(context: android.content.Context) {
    val intent = Intent(context, MyVpnService::class.java)
    context.stopService(intent)
}