package io.github.ryomeblog.coderoam.setup

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import io.github.ryomeblog.coderoam.core.setup.TerminalProbeResult

/**
 * 標準ターミナルの起動可能性を公開APIのみで確認する。
 * DEVELOPMENT_SETTINGS_ENABLED は第三者アプリに常に0を返すため参照しない（v0.5）。
 * 起動可能でも VM 稼働・Linux 初期化済みとは判断しない。
 */
/** テストで差し替えるための抽象（v0.5: テスト用検出器をDIで差し替え）。 */
interface TerminalDetector {
    data class Detail(val result: TerminalProbeResult, val packageName: String?, val note: String)
    fun detect(): Detail
    fun launchTerminal(pkg: String): Boolean
    fun openSettingsFallback(): String
}

class AndroidTerminalDetector(private val context: Context) : TerminalDetector {

    override fun detect(): TerminalDetector.Detail {
        val pm = context.packageManager
        val abis = Build.SUPPORTED_64_BIT_ABIS.toList()
        val unsupported = if (abis.isEmpty()) "64bit ABI がありません" else null
        for (pkg in CANDIDATES) {
            val visible = try {
                pm.getPackageInfo(pkg, 0); true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
            if (!visible) continue
            val launchable = pm.getLaunchIntentForPackage(pkg) != null
            return TerminalDetector.Detail(
                TerminalProbeResult(launchable, packageVisible = true, definitelyUnsupportedReason = unsupported),
                pkg,
                "pkg=$pkg launchable=$launchable abis=$abis sdk=${Build.VERSION.SDK_INT}",
            )
        }
        return TerminalDetector.Detail(
            TerminalProbeResult(launchable = false, packageVisible = false, definitelyUnsupportedReason = unsupported),
            null,
            "既知パッケージ不可視 abis=$abis sdk=${Build.VERSION.SDK_INT}（未有効化・別パッケージ名・非対応のいずれか。断定しない）",
        )
    }

    /** 起動できなければ false。設定画面を開いたこと自体は成功扱いしない。 */
    override fun launchTerminal(pkg: String): Boolean = start(context.packageManager.getLaunchIntentForPackage(pkg))

    /** 開発者向け設定 → 端末情報 → 設定 の順にフォールバック。自動反復起動はしない。 */
    override fun openSettingsFallback(): String {
        val chain = listOf(
            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            Settings.ACTION_DEVICE_INFO_SETTINGS,
            Settings.ACTION_SETTINGS,
        )
        for (action in chain) if (start(Intent(action))) return action
        return "none（手動で設定アプリを開いてください）"
    }

    private fun start(intent: Intent?): Boolean {
        if (intent == null) return false
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    companion object {
        // AOSP と Pixel のパッケージ名候補。実機で確認して ROADMAP の検証記録へ残す（P0-01）。
        val CANDIDATES = listOf(
            "com.android.virtualization.terminal",
            "com.google.android.virtualization.terminal",
        )
    }
}
