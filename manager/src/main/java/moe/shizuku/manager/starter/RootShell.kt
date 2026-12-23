package moe.shizuku.manager.starter

import com.topjohnwu.superuser.NoShellException
import com.topjohnwu.superuser.Shell

/**
 * Root for one start: a shell of its own, closed once the starter has ended. The library's shared
 * one stays open, as root, for as long as this app's process runs.
 */
object RootShell {

    /**
     * Runs what [command] gives, with each line of its output added to [output]; [command] is only
     * asked for once there is root. Returns the exit code, or null without root. Blocks, also on
     * the user's answer to the root request.
     */
    fun run(output: MutableList<String?>? = null, command: () -> String): Int? {
        val shell = try {
            Shell.Builder.create().setFlags(Shell.FLAG_REDIRECT_STDERR).build()
        } catch (e: NoShellException) {
            return null
        }
        return shell.use {
            if (!it.isRoot) return null
            val job = it.newJob().add(command())
            if (output != null) job.to(output)
            job.exec().code
        }
    }
}
