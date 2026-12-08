package mv.engine

/**
 * Decides which strings carry the old package name and must follow the clone's new package.
 * A string is renamed when it equals the old package, starts with `old:` (process names) or
 * starts with `old.` and is not the name of a class (classes keep their names: the code is unchanged).
 */
class PackageRule(val oldPackage: String, val newPackage: String, private val classNames: Set<String>) {
    private val dotPrefix = "$oldPackage."
    private val colonPrefix = "$oldPackage:"

    fun map(s: String): String? = when {
        s == oldPackage -> newPackage
        s.startsWith(colonPrefix) -> newPackage + s.substring(oldPackage.length)
        s.startsWith(dotPrefix) && !isClassName(s) -> newPackage + s.substring(oldPackage.length)
        else -> null
    }

    private fun isClassName(s: String): Boolean {
        if (s in classNames) return true
        // "com.x.Foo$Bar" style inner class names and "com.x.Foo.Bar" where Foo$Bar exists.
        return s.contains('$') && s.substringBefore('$') in classNames
    }

    companion object {
        private val PKG = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

        /** Valid Android package name that also fits the 127-character resources table limit. */
        fun isValidPackage(p: String): Boolean = p.length <= 127 && PKG.matches(p)
    }
}
