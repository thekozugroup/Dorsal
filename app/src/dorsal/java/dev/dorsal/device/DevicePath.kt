package dev.dorsal.device

/** Flipper paths are literal device paths, not host paths or URLs. */
internal object DevicePath {
    private const val MAX_PATH_BYTES = 512
    private const val MAX_NAME_BYTES = 255
    private const val MAX_ARGS_BYTES = 1024

    fun file(path: String): String = validate(path, allowRoot = false)

    fun directory(path: String): String = validate(path, allowRoot = true)

    fun entryName(name: String): String {
        require(name.isNotEmpty() && name != "." && name != "..")
        require(name.none { it == '/' || it == '\\' || it == '\u0000' || it < ' ' || it == '\u007f' })
        require(name.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES)
        return name
    }

    fun args(args: String): String {
        require(args.none { it == '\u0000' || it < ' ' || it == '\u007f' })
        require(args.toByteArray(Charsets.UTF_8).size <= MAX_ARGS_BYTES)
        return args
    }

    private fun validate(path: String, allowRoot: Boolean): String {
        require(path.isNotEmpty() && path.toByteArray(Charsets.UTF_8).size <= MAX_PATH_BYTES)
        require(path.none { it == '\\' || it == '\u0000' || it < ' ' || it == '\u007f' })
        require(!path.contains('%')) { "Encoded path separators and traversal are not accepted" }
        require(path == "/ext" || path == "/int" || path.startsWith("/ext/") || path.startsWith("/int/"))
        require(allowRoot || (path != "/ext" && path != "/int"))
        require(!path.endsWith('/'))
        path.substring(1).split('/').forEach { entryName(it) }
        return path
    }
}
