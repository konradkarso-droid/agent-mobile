package com.uroboros.will

import android.content.Context
import android.content.pm.PackageManager
import com.uroboros.will.forge.ExpenseApk
import java.io.File

/** Проверяем именно возвращённые байты, до публикации файла в общих Загрузках. */
@Suppress("DEPRECATION")
internal fun verifyExpenseApk(context: Context, apk: ExpenseApk.Artifact) {
    val temp = File.createTempFile("forge-", ".apk", context.cacheDir)
    try {
        temp.writeBytes(apk.bytes)
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_PERMISSIONS or
            PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        val info = checkNotNull(context.packageManager.getPackageArchiveInfo(temp.path, flags)) {
            "Android не распознал пакет"
        }
        val signer = info.signingInfo?.apkContentsSigners?.singleOrNull()
        check(signer != null && ExpenseApk.digest(signer.toByteArray()) == apk.certificate) {
            "Android не подтвердил подпись приложения"
        }
        check(info.packageName == "org.forge.expenses.local" &&
            info.applicationInfo?.nonLocalizedLabel?.toString() == "Расходы · Кузница" &&
            info.activities?.singleOrNull()?.name == "org.forge.expenses.MainActivity" &&
            info.requestedPermissions.isNullOrEmpty() && info.services.isNullOrEmpty() &&
            info.receivers.isNullOrEmpty() && info.providers.isNullOrEmpty()) {
            "Пакет отличается от проекта «Расходы»"
        }
    } finally {
        temp.delete()
    }
}
