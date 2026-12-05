package com.artemchep.keyguard.common.model

fun attachmentPreviewKindByFileName(
    fileName: String,
): AttachmentPreviewKind? {
    val extension = fileName.attachmentPreviewFileExtension()
    if (extension in ATTACHMENT_PREVIEW_ARCHIVE_EXTENSIONS) {
        return AttachmentPreviewKind.Archive
    }
    if (extension in ATTACHMENT_PREVIEW_GPG_KEY_EXTENSIONS) {
        return AttachmentPreviewKind.GpgKey
    }
    if (extension in ATTACHMENT_PREVIEW_IMAGE_EXTENSIONS) {
        return AttachmentPreviewKind.Image
    }
    if (extension in ATTACHMENT_PREVIEW_MARKDOWN_EXTENSIONS) {
        return AttachmentPreviewKind.Markdown
    }
    if (extension in ATTACHMENT_PREVIEW_PEM_EXTENSIONS) {
        return AttachmentPreviewKind.Pem
    }
    if (extension in ATTACHMENT_PREVIEW_TABLE_EXTENSIONS) {
        return AttachmentPreviewKind.Table
    }

    val name = fileName.attachmentPreviewFileName().lowercase()
    if (name.isKnownTextAttachmentPreviewFileName() || extension in ATTACHMENT_PREVIEW_TEXT_EXTENSIONS) {
        return AttachmentPreviewKind.Text
    }

    return null
}

fun isAttachmentPreviewSupported(
    fileName: String,
): Boolean = attachmentPreviewKindByFileName(fileName) != null

fun isMarkdownAttachmentPreview(
    fileName: String,
): Boolean = fileName.attachmentPreviewFileExtension() in ATTACHMENT_PREVIEW_MARKDOWN_EXTENSIONS

/**
 * Returns the name of the file to preview, for example `app.log`
 * for both `logs/app.log` and `logs/app.log.gz`.
 */
internal fun String.attachmentPreviewFileName(): String {
    val path = attachmentPreviewPath()
    val separatorIndex = path.indexOfLast { it == '/' || it == '\\' }
    return if (separatorIndex != -1 && separatorIndex < path.length - 1) {
        path.substring(separatorIndex + 1)
    } else {
        path
    }
}

/**
 * Returns the extension of the file to preview, for example `log`
 * for both `app.log` and `app.log.gz`.
 */
internal fun String.attachmentPreviewFileExtension(): String? {
    val path = attachmentPreviewPath()
    val separatorIndex = path.indexOfLast { it == '/' || it == '\\' }
    val extensionIndex = path.indexOfLast { it == '.' }
    return if (extensionIndex != -1 && extensionIndex > separatorIndex && extensionIndex < path.length - 1) {
        path.substring(extensionIndex + 1).lowercase()
    } else {
        null
    }
}

/**
 * Returns `true` if this is a Gzip file. A Gzip file is
 * previewed as the file it wraps.
 */
internal fun String.isAttachmentPreviewGzip(): Boolean =
    endsWith(ATTACHMENT_PREVIEW_GZIP_SUFFIX, ignoreCase = true)

private fun String.attachmentPreviewPath(): String =
    if (isAttachmentPreviewGzip()) {
        dropLast(ATTACHMENT_PREVIEW_GZIP_SUFFIX.length)
    } else {
        this
    }

private const val ATTACHMENT_PREVIEW_GZIP_SUFFIX = ".gz"

private val ATTACHMENT_PREVIEW_ARCHIVE_EXTENSIONS = setOf(
    "zip",
    "jar",
    "apk",
    "epub",
    "cbz",
)

private val ATTACHMENT_PREVIEW_GPG_KEY_EXTENSIONS = setOf(
    "asc",
    "gpg",
    "pgp",
)

private val ATTACHMENT_PREVIEW_IMAGE_EXTENSIONS = setOf(
    "png",
    "jpg",
    "jpeg",
    "jfif",
    "jpe",
    "gif",
    "bmp",
    "webp",
    "heic",
    "heif",
)

private val ATTACHMENT_PREVIEW_MARKDOWN_EXTENSIONS = setOf(
    "md",
    "markdown",
    "mdown",
    "mdwn",
    "mkd",
    "mkdn",
    "mkdown",
)

private val ATTACHMENT_PREVIEW_PEM_EXTENSIONS = setOf(
    "pem",
)

private val ATTACHMENT_PREVIEW_TABLE_EXTENSIONS = setOf(
    "csv",
    "tsv",
)

private val ATTACHMENT_PREVIEW_TEXT_EXTENSIONS = setOf(
    "ada",
    "adb",
    "ads",
    "applescript",
    "as",
    "ascx",
    "asm",
    "asmx",
    "asp",
    "aspx",
    "atom",
    "bas",
    "bash",
    "bashrc",
    "bat",
    "bbcolors",
    "bdsgroup",
    "bdsproj",
    "bib",
    "bowerrc",
    "c",
    "cbl",
    "cc",
    "cer",
    "cfc",
    "cfg",
    "cfm",
    "cfml",
    "cgi",
    "cjs",
    "clj",
    "cls",
    "cmake",
    "cmd",
    "cnf",
    "cob",
    "coffee",
    "coffeekup",
    "command",
    "conf",
    "config",
    "cpp",
    "cpt",
    "cpy",
    "crt",
    "cs",
    "csh",
    "cson",
    "csr",
    "css",
    "csslintrc",
    "ctl",
    "cts",
    "curlrc",
    "cxx",
    "dart",
    "dfm",
    "diff",
    "dockerfile",
    "dockerignore",
    "dof",
    "dpk",
    "dproj",
    "dtd",
    "eco",
    "editorconfig",
    "ejs",
    "el",
    "emacs",
    "eml",
    "ent",
    "env",
    "erb",
    "erl",
    "eslintignore",
    "eslintrc",
    "ex",
    "exs",
    "f",
    "f03",
    "f77",
    "f90",
    "f95",
    "fish",
    "for",
    "fpp",
    "frm",
    "ftn",
    "gemrc",
    "gitattributes",
    "gitconfig",
    "gitignore",
    "gitkeep",
    "gitmodules",
    "go",
    "gpp",
    "gradle",
    "groovy",
    "groupproj",
    "grunit",
    "gtmpl",
    "gvimrc",
    "h",
    "haml",
    "hbs",
    "hgignore",
    "hh",
    "hpp",
    "hrl",
    "hs",
    "hta",
    "htaccess",
    "htc",
    "htm",
    "html",
    "htpasswd",
    "hxx",
    "iced",
    "ics",
    "ifb",
    "inc",
    "ini",
    "ino",
    "int",
    "irbrc",
    "itcl",
    "itermcolors",
    "itk",
    "jade",
    "java",
    "jhtm",
    "jhtml",
    "js",
    "jscsrc",
    "jshintignore",
    "jshintrc",
    "json",
    "json5",
    "jsonc",
    "jsonld",
    "jsp",
    "jspx",
    "jsx",
    "key",
    "ksh",
    "kt",
    "kts",
    "less",
    "lhs",
    "lisp",
    "log",
    "ls",
    "lsp",
    "lua",
    "m",
    "mak",
    "makefile",
    "map",
    "master",
    "mdx",
    "metadata",
    "mht",
    "mhtml",
    "mjs",
    "mk",
    "ml",
    "mli",
    "mm",
    "mts",
    "mxml",
    "nfm",
    "nfo",
    "njk",
    "noon",
    "npmignore",
    "npmrc",
    "nvmrc",
    "ops",
    "ovpn",
    "pas",
    "pasm",
    "patch",
    "pbxproj",
    "pch",
    "pg",
    "php",
    "php3",
    "php4",
    "php5",
    "phpt",
    "phtml",
    "pir",
    "pl",
    "pm",
    "pmc",
    "pod",
    "pot",
    "properties",
    "props",
    "ps1",
    "pt",
    "pub",
    "pug",
    "py",
    "r",
    "rake",
    "rakefile",
    "rb",
    "rdoc",
    "rdoc_options",
    "resx",
    "rhtml",
    "rjs",
    "rlib",
    "rmd",
    "ron",
    "rs",
    "rss",
    "rst",
    "rtf",
    "rvmrc",
    "rxml",
    "s",
    "sass",
    "scala",
    "scm",
    "scss",
    "seestyle",
    "sh",
    "shtml",
    "sls",
    "spec",
    "sql",
    "ss",
    "sss",
    "st",
    "strings",
    "sty",
    "styl",
    "stylus",
    "sub",
    "sublime-build",
    "sublime-commands",
    "sublime-completions",
    "sublime-keymap",
    "sublime-macro",
    "sublime-menu",
    "sublime-project",
    "sublime-settings",
    "sublime-workspace",
    "sv",
    "svc",
    "svg",
    "swift",
    "t",
    "tcl",
    "tcsh",
    "terminal",
    "tex",
    "text",
    "textile",
    "tg",
    "tmlanguage",
    "tmtheme",
    "tmpl",
    "toml",
    "tpl",
    "ts",
    "tsx",
    "tt",
    "tt2",
    "ttml",
    "txt",
    "v",
    "vb",
    "vbs",
    "vcard",
    "vcf",
    "vh",
    "vhd",
    "vhdl",
    "vim",
    "viminfo",
    "vimrc",
    "vue",
    "webapp",
    "wxml",
    "wxss",
    "x-php",
    "xaml",
    "xht",
    "xhtml",
    "xml",
    "xs",
    "xsd",
    "xsl",
    "xslt",
    "yaml",
    "yml",
    "zsh",
    "zshrc",
) + ATTACHMENT_PREVIEW_MARKDOWN_EXTENSIONS

private fun String.isKnownTextAttachmentPreviewFileName(): Boolean =
    this == ".env" ||
        startsWith(".env.") ||
        this == ".editorconfig" ||
        this == ".gitattributes" ||
        this == ".gitignore" ||
        this == ".dockerignore" ||
        this == "dockerfile" ||
        startsWith("dockerfile.") ||
        this == "containerfile" ||
        startsWith("containerfile.") ||
        this == "makefile" ||
        startsWith("makefile.") ||
        this == "readme" ||
        this == "license" ||
        this == "licence" ||
        this == "copying" ||
        this == "notice" ||
        this == "gemfile" ||
        this == "rakefile"
