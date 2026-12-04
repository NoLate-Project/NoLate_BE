package com.noLate.eta.simulator

import com.google.auth.oauth2.ServiceAccountCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.noLate.notification.application.PushClient
import com.noLate.notification.application.PushPayloadRejectedException
import com.noLate.notification.application.PushProviderUnavailableException
import com.noLate.notification.application.PushSendResult
import com.noLate.notification.infrastructure.FirebasePushClient
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties

/** Production FCM transport restricted to the installation and the first app-created test schedule. */
class InstalledSimulatorPushClient(private val registrationFile: Path) : PushClient, AutoCloseable {
    // A fresh login can rotate the FCM token. Pin it after that login and before the UI creates the schedule.
    private val fingerprint by lazy {
        if (!Files.isRegularFile(registrationFile)) throw PushProviderUnavailableException()
        HexFormat.of().parseHex(Files.readString(registrationFile).trim()).also { require(it.size == 32) }
    }
    private val schedule = System.getProperty("nolate.eta.overnight-first-schedule-id").toLong()
        .also { require(it in 363L..1_000_000_000L) }
    private val firebase: FirebaseApp
    private val client: PushClient

    init {
        val settings = Properties().apply { Files.newBufferedReader(Path.of("env.local.properties")).use(::load) }
        val credentials = Files.newInputStream(Path.of(settings.getProperty("FIREBASE_CREDENTIALS_PATH")))
            .use(ServiceAccountCredentials::fromStream)
        require(credentials.projectId == settings.getProperty("FIREBASE_PROJECT_ID") &&
            credentials.projectId == System.getenv("NOLATE_ETA_SIMULATOR_FIREBASE_PROJECT"))
        val options = FirebaseOptions.builder().setCredentials(credentials).setProjectId(credentials.projectId)
            .setConnectTimeout(3500).setReadTimeout(7000).setWriteTimeout(4000).build()
        firebase = FirebaseApp.initializeApp(options, "installed-eta-simulator")
        client = FirebasePushClient(FirebaseMessaging.getInstance(firebase))
    }

    override fun sendToToken(token: String, title: String, body: String, data: Map<String, String>): PushSendResult {
        val recipient = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        if (!MessageDigest.isEqual(fingerprint, recipient) || data["recipientMemberId"] != "296" ||
            data["scheduleId"] != schedule.toString() ||
            data["type"] !in setOf("DEPARTURE_ALARM_SYNC", "SCHEDULE_DEPARTURE_REMINDER")) {
            throw PushPayloadRejectedException("Outside the installed simulator test scope.")
        }
        return client.sendToToken(token, title, body, data)
    }

    override fun close() = firebase.delete()
}
