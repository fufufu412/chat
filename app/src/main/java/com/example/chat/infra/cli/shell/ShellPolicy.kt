package com.example.chat.infra.cli.shell

/**
 * Shell 命令安全策略决策器。
 *
 * 与旧 `SecurityValidator.validateShellCommand` 的区别：
 * - 旧实现：按字符串前缀放行（`startsWith("am ")` 即过白名单），整段送 `sh -c`，
 *   攻击者可借 `;` `&&` `|` `$()` 注入。
 * - 新实现：在 [ShellCommand] 结构上做"程序名 + 子命令枚举"匹配，
 *   并对 argv 中任何 shell 元字符直接拒绝（即使最终走 argv 直传，也作为防御深度）。
 *
 * 决策结果：
 * - [Decision.Allow]：可直接执行
 * - [Decision.NeedAuth]：不在白名单，需用户授权后执行
 * - [Decision.Deny]：永久禁止（即使授权也不执行）
 */
sealed class Decision {
    data class Allow(val reason: String) : Decision()
    data class NeedAuth(val reason: String) : Decision()
    data class Deny(val reason: String) : Decision()
}

object ShellPolicy {

    /** 程序级硬禁止：无论 argv 如何，一律拒绝 */
    private val HARD_DENIED_PROGRAMS = setOf(
        "rm", "dd", "mkfs", "format", "reboot", "shutdown",
        "su", "chmod", "chown", "mount", "umount",
        "iptables", "ip6tables", "tc",
        "setprop"  // setprop 可篡改系统属性，禁止
    )

    /** 仅允许读取的 system property（getprop 的子白名单） */
    private val SAFE_PROPS = setOf(
        "ro.build.version.sdk",
        "ro.build.version.release",
        "ro.product.model",
        "ro.product.brand",
        "ro.product.manufacturer",
        "ro.product.name",
        "ro.build.fingerprint"
        // 显式排除 ro.serialno / persist.sys.* / gsm.* / net.* 等敏感项
    )

    /** dumpsys 子目标白名单（避免 dumpsys account/sms/telephony 泄漏隐私） */
    private val SAFE_DUMPSYS_SECTIONS = setOf(
        "activity", "package", "window", "input_method",
        "battery", "meminfo", "cpuinfo", "display", "power"
    )

    /** 程序规则表 */
    private val rules: Map<String, ProgramRule> = mapOf(
        "input" to ProgramRule(
            allowedSubs = setOf("tap", "swipe", "text", "keyevent", "keycombination", "draganddrop", "press", "roll"),
        ),
        "am" to ProgramRule(
            allowedSubs = setOf("start", "start-activity", "broadcast", "startservice", "start-service"),
            deniedSubs = setOf(
                "force-stop", "kill", "kill-all", "instrument",
                "clear-debug-app", "set-debug-app", "monitor",
                "set-watch-heap", "clear-watch-heap"
            )
        ),
        "pm" to ProgramRule(
            // 仅允许只读子命令
            allowedSubs = setOf("list", "path", "dump", "resolve-activity", "get-install-location"),
            deniedSubs = setOf(
                "install", "install-create", "install-write", "install-commit",
                "uninstall", "clear", "disable", "disable-user", "disable-until-used",
                "enable", "default-state", "hide", "unhide", "suspend", "unsuspend",
                "grant", "revoke", "reset-permissions",
                "set-home-activity", "set-installer", "trim-caches"
            )
        ),
        "wm" to ProgramRule(
            allowedSubs = setOf("size", "density"),
            deniedSubs = setOf("overscan", "user-rotation", "scaling", "set-ignore-orientation-request")
        ),
        "screencap" to ProgramRule(allowAny = true),
        "settings" to ProgramRule(
            // get / list 只读放行；put / delete 落到 NeedAuth
            allowedSubs = setOf("get", "list")
        ),
        "getprop" to ProgramRule(
            argsValidator = { args -> args.isEmpty() || (args.size == 1 && args[0] in SAFE_PROPS) }
        ),
        "dumpsys" to ProgramRule(
            argsValidator = { args -> args.isNotEmpty() && args[0] in SAFE_DUMPSYS_SECTIONS }
        ),
        "ls" to ProgramRule(allowAny = true),
        "cat" to ProgramRule(allowAny = true),
        "echo" to ProgramRule(allowAny = true),
        "monkey" to ProgramRule(allowAny = true)
    )

    /**
     * 决策入口。
     *
     * 即使最终通过 argv 直传给远端进程（绕过 sh），仍要求 argv 各元素不含 shell 元字符。
     * 原因：远端进程是否会再次把参数交给某个二级 shell（例如 `sh -c "$1"` 这种 wrapper）
     * 是不可控的；从 argv 层面禁止元字符，是纵深防御的最后一道。
     */
    fun decide(cmd: ShellCommand): Decision {
        // 1) 程序级硬禁止
        if (cmd.program in HARD_DENIED_PROGRAMS) {
            return Decision.Deny("命令 ${cmd.program} 被永久禁止")
        }

        // 2) 元字符防御深度：argv 的任何元素都不允许含 shell 元字符
        val metaArg = cmd.argv.firstOrNull(::hasShellMeta)
        if (metaArg != null) {
            return Decision.Deny("参数包含 shell 元字符: \"$metaArg\"")
        }

        // 3) 程序规则匹配
        val rule = rules[cmd.program]
            ?: return Decision.NeedAuth("${cmd.program} 不在内置白名单")

        val sub = cmd.subCommand
        val argsAfterProgram = cmd.argv.drop(1)
        val argsAfterSub = cmd.argv.drop(2)

        // 子命令显式拒绝
        if (sub != null && sub in rule.deniedSubs) {
            return Decision.Deny("子命令 \"$sub\" 被禁止")
        }

        return when {
            rule.allowAny -> Decision.Allow("${cmd.program} allow-any")
            sub != null && sub in rule.allowedSubs -> {
                if (rule.argsValidator?.invoke(argsAfterSub) == false) {
                    Decision.NeedAuth("子命令参数不在安全集合")
                } else {
                    Decision.Allow("${cmd.program} ${sub}")
                }
            }
            rule.argsValidator != null && rule.argsValidator.invoke(argsAfterProgram) -> {
                Decision.Allow("${cmd.program} args-validated")
            }
            else -> Decision.NeedAuth("${cmd.program} 子命令 \"${sub ?: ""}\" 不在白名单")
        }
    }

    private fun hasShellMeta(s: String): Boolean {
        if (s.isEmpty()) return false
        for (c in s) {
            if (c in "`$;&|<>\n\r") return true
        }
        // 防御 $( 与 && / || 等组合
        if (s.contains("\$(") || s.contains("&&") || s.contains("||")) return true
        return false
    }

    private data class ProgramRule(
        val allowedSubs: Set<String> = emptySet(),
        val deniedSubs: Set<String> = emptySet(),
        val allowAny: Boolean = false,
        val argsValidator: ((List<String>) -> Boolean)? = null,
    )
}
