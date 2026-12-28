package com.dogukan.isler

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object PinRules {
    const val LENGTH = 4
    const val DEFAULT = "1234"
    private const val FREE_ATTEMPTS = 5

    fun isValid(pin: String) = pin.length == LENGTH && pin.all { it in '0'..'9' }

    /** Waiting time after this many wrong attempts in a row: none for the first four, then 30 s doubling up to 15 min. */
    fun waitSeconds(failures: Int) = if (failures < FREE_ATTEMPTS) 0 else minOf(900, 30 shl minOf(failures - FREE_ATTEMPTS, 5))

    fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)).encoded
}

/** Asks for the PIN when the app starts and after it has been in the background for a while. */
class AppLock(pins: () -> PinDao) : Application.ActivityLifecycleCallbacks {
    private val dao by lazy(pins)
    private val mutex = Mutex()
    private val _locked = MutableStateFlow(true)
    val locked: StateFlow<Boolean> get() = _locked

    // Uptime instead of the clock: changing the phone's time must not end a wait. Restarting the app starts the wait again.
    private var waitUntil = 0L
    private var loaded = false
    private var visible = 0
    private var hiddenAt = 0L

    fun secondsLeft(): Int = ((waitUntil - SystemClock.elapsedRealtime() + 999) / 1000).toInt().coerceAtLeast(0)

    fun failureText() = secondsLeft().let { if (it > 0) "Çok fazla yanlış deneme. $it sn bekle." else "Şifre yanlış" }

    suspend fun prepare() = mutex.withLock { load() }.let { }

    suspend fun isDefault() = mutex.withLock { load().isDefault }

    suspend fun unlock(pin: String): Boolean = mutex.withLock { matches(pin) }.also { if (it) _locked.value = false }

    suspend fun change(current: String, new: String): Boolean = mutex.withLock {
        require(PinRules.isValid(new))
        matches(current).also { if (it) dao.save(create(new, isDefault = false)) }
    }

    private suspend fun load(): Pin {
        val pin = dao.find() ?: create(PinRules.DEFAULT, isDefault = true).also { dao.save(it) }
        if (!loaded) startWait(pin.failures)
        loaded = true
        return pin
    }

    private suspend fun matches(input: String): Boolean {
        val pin = load()
        if (secondsLeft() > 0) return false
        // Counted before the check, so closing the app in between does not give a free attempt.
        dao.setFailures(pin.failures + 1)
        val correct = withContext(Dispatchers.Default) { MessageDigest.isEqual(PinRules.hash(input, pin.salt), pin.hash) }
        if (correct) dao.setFailures(0) else startWait(pin.failures + 1)
        return correct
    }

    private fun startWait(failures: Int) {
        waitUntil = SystemClock.elapsedRealtime() + PinRules.waitSeconds(failures) * 1000L
    }

    private suspend fun create(pin: String, isDefault: Boolean): Pin = withContext(Dispatchers.Default) {
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        Pin(salt = salt, hash = PinRules.hash(pin, salt), isDefault = isDefault)
    }

    override fun onActivityStarted(activity: Activity) {
        if (visible++ == 0 && SystemClock.elapsedRealtime() - hiddenAt > GRACE_MS) _locked.value = true
    }

    override fun onActivityStopped(activity: Activity) {
        if (--visible == 0) hiddenAt = SystemClock.elapsedRealtime()
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) {
        // Keeps the tasks out of the recent apps preview.
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(false)
    }

    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private companion object {
        /** Long enough for the camera or a file picker, short enough for a phone left on a table. */
        const val GRACE_MS = 30_000L
    }
}
