package com.masync.app.calls

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.masync.app.MasyncApp

/**
 * Minimal in-call UI shown on the phone when MacSync is the default dialer.
 * This is required because IN_CALL_SERVICE_UI=true. The Mac floating panel is
 * the primary UI; this is a fallback for when the user is looking at the phone.
 */
class InCallActivity : ComponentActivity() {

    companion object {
        const val EXTRA_CALL_ID = "callId"
        const val EXTRA_NUMBER = "number"
        const val EXTRA_NAME = "name"
        const val EXTRA_STATE = "state"

        @Volatile
        var currentCallId: String? = null

        @Volatile
        var currentNumber: String = ""

        @Volatile
        var currentName: String? = null

        @Volatile
        var currentState: String = "incoming"

        fun update(callId: String?, number: String, name: String?, state: String) {
            currentCallId = callId
            currentNumber = number
            currentName = name
            currentState = state
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callId = intent.getStringExtra(EXTRA_CALL_ID) ?: currentCallId
        val number = intent.getStringExtra(EXTRA_NUMBER) ?: currentNumber
        val name = intent.getStringExtra(EXTRA_NAME) ?: currentName
        val state = intent.getStringExtra(EXTRA_STATE) ?: currentState
        update(callId, number, name, state)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    InCallScreen()
                }
            }
        }
    }

    @Composable
    private fun InCallScreen() {
        val state by remember { mutableStateOf(currentState) }
        val name by remember { mutableStateOf(currentName ?: currentNumber) }
        val number by remember { mutableStateOf(currentNumber) }

        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            Spacer(Modifier.height(40.dp))

            // Caller avatar
            Icon(
                Icons.Filled.Person,
                contentDescription = null,
                modifier = Modifier.size(80.dp),
                tint = MaterialTheme.colorScheme.primary
            )

            // Caller info
            Text(name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (currentName != null) {
                Text(number, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
            }
            Text(
                state.replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.tertiary
            )

            Spacer(Modifier.height(24.dp))

            // Action buttons
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (state == "incoming" || state == "ringing") {
                    // Answer
                    Button(
                        onClick = {
                            CallService.applyAction(currentCallId, "answer", null, null)
                        },
                        modifier = Modifier.size(72.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CAF50))
                    ) { Icon(Icons.Filled.Call, contentDescription = "Answer", modifier = Modifier.size(32.dp)) }

                    Spacer(Modifier.width(48.dp))

                    // Decline
                    Button(
                        onClick = {
                            CallService.applyAction(currentCallId, "decline", null, null)
                        },
                        modifier = Modifier.size(72.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF44336))
                    ) { Icon(Icons.Filled.CallEnd, contentDescription = "Decline", modifier = Modifier.size(32.dp)) }
                } else if (state == "connected" || state == "held") {
                    // End
                    Button(
                        onClick = {
                            CallService.applyAction(currentCallId, "end", null, null)
                        },
                        modifier = Modifier.size(72.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF44336))
                    ) { Icon(Icons.Filled.CallEnd, contentDescription = "End", modifier = Modifier.size(32.dp)) }
                }
            }

            Spacer(Modifier.height(40.dp))

            Text("Call controlled from Mac", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
    }
}
