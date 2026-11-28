package com.example.vkweb.media

import java.io.File
import java.io.OutputStream

/** Подготовка файла до видимой публикации. Ошибка или отмена не оставляют .part. */
internal object MusicCachePublication {
    fun stage(part: File, current: () -> Boolean, write: (OutputStream) -> Unit, commit: () -> Boolean): Boolean {
        if (!current()) return false
        try {
            part.outputStream().use(write)
            return current() && commit()
        } finally {
            part.delete()
        }
    }

    /** Готовый файл лежит рядом с целью. При отказе операция не переключается на копирование. */
    fun rename(part: File, target: File): Boolean = part.renameTo(target)
}
