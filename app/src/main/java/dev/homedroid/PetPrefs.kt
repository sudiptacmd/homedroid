package dev.homedroid

import android.content.Context

/** The dock companion's settings and saved state, in their own SharedPreferences file ("pet"). */
class PetPrefs(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("pet", Context.MODE_PRIVATE)

    /** Off until the user turns it on in Dock's customisation sheet. */
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()

    /** A [PetCore.Coat] id. */
    var coat: String
        get() = PetCore.Coat.of(prefs.getString("coat", null)).id
        set(v) = prefs.edit().putString("coat", PetCore.Coat.of(v).id).apply()

    var name: String
        get() = PetCore.cleanName(prefs.getString("name", null))
        set(v) = prefs.edit().putString("name", PetCore.cleanName(v)).apply()

    /** Off: the cat is tinted with the dock's accent colour instead of its own colours. */
    var fullColour: Boolean
        get() = prefs.getBoolean("full_colour", true)
        set(v) = prefs.edit().putBoolean("full_colour", v).apply()

    /** On: sit, lie around and play through the day. Off: always the mood's plain pose. */
    var varyPose: Boolean
        get() = prefs.getBoolean("vary_pose", true)
        set(v) = prefs.edit().putBoolean("vary_pose", v).apply()

    /** On: the server's health (running, needs attention) affects the cat. */
    var serverTie: Boolean
        get() = prefs.getBoolean("server_tie", true)
        set(v) = prefs.edit().putBoolean("server_tie", v).apply()

    var state: PetCore.State
        get() = PetCore.parse(prefs.getString("state", null))
        set(v) = prefs.edit().putString("state", PetCore.serialize(v)).apply()
}
