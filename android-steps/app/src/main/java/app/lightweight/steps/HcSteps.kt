package app.lightweight.steps

import android.content.Context
import android.content.Intent
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Health Connect — общее хранилище здоровья Android. Туда пишут Samsung Health, Mi Fitness, Google Fit,
 * OnePlus/OPPO Health, Garmin, Fitbit и др. Сумма шагов там уже без двойного счёта между приложениями.
 * Вызывать только НЕ из главного потока (runBlocking).
 */
object HcSteps {
    /** Что показало последнее чтение: какие приложения пишут шаги или почему не прочиталось (для экрана приложения). */
    @JvmStatic
    @Volatile
    var info: String = ""

    private fun appName(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Throwable) { pkg }

    const val READ_STEPS = "android.permission.health.READ_STEPS"
    const val READ_BG = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"
    const val READ_HR = "android.permission.health.READ_HEART_RATE"

    @JvmStatic
    fun available(ctx: Context): Boolean = try {
        HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE
    } catch (e: Throwable) { false }

    /** Нужно установить/обновить Health Connect (Android 13 и старше). */
    @JvmStatic
    fun needsInstall(ctx: Context): Boolean = try {
        HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED
    } catch (e: Throwable) { false }

    @JvmStatic
    fun permissionIntent(ctx: Context): Intent =
        PermissionController.createRequestPermissionResultContract().createIntent(ctx, setOf(READ_STEPS, READ_BG, READ_HR))

    @JvmStatic
    fun granted(ctx: Context): Boolean = available(ctx) && runBlocking {
        try {
            HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions().contains(READ_STEPS)
        } catch (e: Throwable) { false }
    }

    /** Шаги за день (дата yyyy-MM-dd) по Health Connect; -1 — нет доступа (нет разрешения, приложение в фоне и т. п.). */
    @JvmStatic
    fun daySteps(ctx: Context, date: String): Long {
        if (!available(ctx)) return -1L
        return runBlocking {
            try {
                val zone = ZoneId.systemDefault()
                val d = LocalDate.parse(date)
                val start = d.atStartOfDay(zone).toInstant()
                val end = minOf(d.plusDays(1).atStartOfDay(zone).toInstant(), Instant.now())
                if (!end.isAfter(start)) return@runBlocking 0L
                val r = HealthConnectClient.getOrCreate(ctx).aggregate(
                    AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), TimeRangeFilter.between(start, end))
                )
                val n = r[StepsRecord.COUNT_TOTAL] ?: 0L
                val apps = r.dataOrigins.map { appName(ctx, it.packageName) }.distinct()
                info = if (apps.isEmpty()) "в Health Connect нет шагов за этот день — ни одно приложение их туда не записывает"
                       else "пишут шаги: " + apps.joinToString(", ")
                n
            } catch (e: SecurityException) {
                info = "нет доступа: телефон разрешает читать Health Connect только при открытом приложении"
                -1L
            } catch (e: Throwable) {
                info = "ошибка чтения: " + (e.message ?: e.javaClass.simpleName).take(80)
                -1L
            }
        }
    }

    /** Есть ли разрешение читать пульс. */
    @JvmStatic
    fun hrGranted(ctx: Context): Boolean = available(ctx) && runBlocking {
        try {
            HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions().contains(READ_HR)
        } catch (e: Throwable) { false }
    }

    /**
     * Минуты по пульсовым зонам за день (пульс с часов/браслета через Health Connect):
     * [0] 50–60%, [1] 60–70%, [2] 70–80%, [3] 80–90%, [4] 90%+ от максимального пульса. null — нет доступа или данных.
     */
    @JvmStatic
    fun hrZones(ctx: Context, date: String, maxHr: Int): IntArray? {
        if (!available(ctx) || maxHr < 100) return null
        return runBlocking {
            try {
                val zone = ZoneId.systemDefault()
                val d = LocalDate.parse(date)
                val start = d.atStartOfDay(zone).toInstant()
                val end = minOf(d.plusDays(1).atStartOfDay(zone).toInstant(), Instant.now())
                if (!end.isAfter(start)) return@runBlocking null
                val client = HealthConnectClient.getOrCreate(ctx)
                val samples = ArrayList<HeartRateRecord.Sample>()
                var token: String? = null
                var pages = 0
                do {
                    val resp = client.readRecords(ReadRecordsRequest(HeartRateRecord::class, TimeRangeFilter.between(start, end), pageToken = token))
                    resp.records.forEach { samples.addAll(it.samples) }
                    token = resp.pageToken
                    pages++
                } while (token != null && pages < 20)
                if (samples.isEmpty()) return@runBlocking null
                samples.sortBy { it.time }
                val sec = LongArray(5)
                for (i in 0 until samples.size - 1) {
                    val a = samples[i]
                    val gap = samples[i + 1].time.epochSecond - a.time.epochSecond
                    if (gap <= 0L || gap > 300L) continue
                    val pct = a.beatsPerMinute * 100L / maxHr
                    val z = when {
                        pct >= 90L -> 4
                        pct >= 80L -> 3
                        pct >= 70L -> 2
                        pct >= 60L -> 1
                        pct >= 50L -> 0
                        else -> -1
                    }
                    if (z >= 0) sec[z] += gap
                }
                IntArray(5) { (sec[it] / 60L).toInt() }
            } catch (e: Throwable) { null }
        }
    }
}
