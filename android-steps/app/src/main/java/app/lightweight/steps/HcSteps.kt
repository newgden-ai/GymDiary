package app.lightweight.steps

import android.content.Context
import android.content.Intent
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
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
    const val READ_STEPS = "android.permission.health.READ_STEPS"
    const val READ_BG = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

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
        PermissionController.createRequestPermissionResultContract().createIntent(ctx, setOf(READ_STEPS, READ_BG))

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
                r[StepsRecord.COUNT_TOTAL] ?: 0L
            } catch (e: Throwable) { -1L }
        }
    }
}
