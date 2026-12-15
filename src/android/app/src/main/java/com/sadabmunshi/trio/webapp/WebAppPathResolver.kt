package com.sadabmunshi.trio.webapp

import android.content.Context
import com.sadabmunshi.trio.data.db.WebAppShortcutEntity
import com.sadabmunshi.trio.data.repository.WebAppShortcutRepository
import com.sadabmunshi.trio.sandbox.PRootKernel
import java.io.File

/**
 * T-pwa-1 (renamed Pwa → WebApp): resolve the stored
 * ([WebAppShortcutEntity.pathScope], [WebAppShortcutEntity.scopeContext],
 * [WebAppShortcutEntity.htmlPath]) triple back to a host File. Returns
 * null if the file no longer exists — caller should surface a "source
 * missing" UI instead of crashing.
 *
 *   - session_attachment → `<filesDir>/sessions/<sessionId>/attachments/<htmlPath>`
 *     (htmlPath relative to the session's attachments dir; absolute paths
 *      under /var/trio/<sub>/ are also accepted via resolveSessionHostPath)
 *   - shared             → resolved via [PRootKernel.resolveHostPath]
 *   - mount              → resolved via [PRootKernel.resolveHostPath]
 *                          (longest-prefix match against bindMounts)
 */
object WebAppPathResolver {

    fun resolve(context: Context, shortcut: WebAppShortcutEntity): File? {
        val file = when (shortcut.pathScope) {
            WebAppShortcutRepository.SCOPE_SESSION_ATTACHMENT -> resolveSession(context, shortcut)
            WebAppShortcutRepository.SCOPE_SHARED -> PRootKernel.resolveHostPath(shortcut.htmlPath)
            WebAppShortcutRepository.SCOPE_MOUNT -> PRootKernel.resolveHostPath(shortcut.htmlPath)
            else -> null
        }
        return file?.takeIf { it.exists() && it.isFile }
    }

    /**
     * T-pwa-3: reverse-resolve a host file path to a `(pathScope,
     * scopeContext, linuxPath)` triple suitable for
     * [WebAppShortcutRepository.create]. Walks the
     * [PRootKernel.bindMounts] map looking for an entry whose host
     * directory is a prefix of [hostFile]; returns null if none matches
     * (caller should hide the "Add to Home Screen" menu item).
     *
     * Mapping rules:
     *  - `/var/trio/shared` bind  → `pathScope = "shared"`,  `scopeContext = null`
     *  - `/var/trio/mounts/<n>`   → `pathScope = "mount"`,   `scopeContext = "<n>"`
     *  - everything else (incl. memory/skills, per-session subdirs, rootfs) → null
     */
    fun inferScope(hostFile: File): Triple<String, String?, String>? {
        val hostAbs = hostFile.absolutePath
        // Longest host-prefix wins, mirroring resolveHostPath's longest-key match.
        val sorted = com.sadabmunshi.trio.sandbox.PRootKernel
            .bindMounts.entries.sortedByDescending { it.value.length }
        for ((linuxPrefix, hostBase) in sorted) {
            val baseNorm = hostBase.trimEnd('/')
            if (hostAbs == baseNorm || hostAbs.startsWith("$baseNorm/")) {
                val tail = hostAbs.removePrefix(baseNorm).removePrefix("/")
                val linuxPath = if (tail.isEmpty()) linuxPrefix else "$linuxPrefix/$tail"
                return when {
                    linuxPrefix == "/var/trio/shared" ->
                        Triple(WebAppShortcutRepository.SCOPE_SHARED, null, linuxPath)
                    linuxPrefix.startsWith("/var/trio/mounts/") -> {
                        val mountName = linuxPrefix.removePrefix("/var/trio/mounts/")
                            .substringBefore('/')
                        Triple(WebAppShortcutRepository.SCOPE_MOUNT, mountName, linuxPath)
                    }
                    else -> null  // memory/skills/etc — no WebApp support
                }
            }
        }
        return null
    }

    private fun resolveSession(context: Context, shortcut: WebAppShortcutEntity): File? {
        val sessionId = shortcut.scopeContext ?: return null
        // Absolute /var/trio/<perSession>/... — go through PRootKernel which
        // knows how to map per-session subdirs to <filesDir>/trio-sessions/<id>/<sub>.
        if (shortcut.htmlPath.startsWith("/var/trio/")) {
            return PRootKernel.resolveSessionHostPath(sessionId, shortcut.htmlPath, context)
        }
        // Relative path — under the session's attachments dir.
        val attachmentsDir = File(context.filesDir, "sessions/$sessionId/attachments")
        return File(attachmentsDir, shortcut.htmlPath)
    }
}
