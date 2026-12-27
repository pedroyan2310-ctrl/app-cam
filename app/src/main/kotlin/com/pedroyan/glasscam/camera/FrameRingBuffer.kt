package com.pedroyan.glasscam.camera

import android.graphics.Bitmap
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Guarda os últimos N frames (já como Bitmap pequeno, pronto pra encodar) em
 * memória. É isso que dá à Live Photo o pedaço "de antes" de apertar o
 * disparador — igual ao Live Photo do iPhone, que também já está gravando
 * antes do toque.
 *
 * Fica alimentado continuamente por um `ImageAnalysis` do CameraX enquanto o
 * modo Live estiver ativo (ver [com.pedroyan.glasscam.camera.CameraController]).
 * Frames antigos são reciclados (`Bitmap.recycle()`) assim que saem da
 * janela, pra não vazar memória com fotos de 32MP relevantes.
 */
class FrameRingBuffer(private val maxFrames: Int) {

    private data class Frame(val bitmap: Bitmap, val timestampNanos: Long)

    private val lock = ReentrantLock()
    private val frames = ArrayDeque<Frame>()

    fun push(bitmap: Bitmap, timestampNanos: Long = System.nanoTime()) {
        lock.withLock {
            frames.addLast(Frame(bitmap, timestampNanos))
            while (frames.size > maxFrames) {
                frames.removeFirst().bitmap.recycle()
            }
        }
    }

    /** Snapshot imutável da janela atual, da mais antiga pra mais nova. */
    fun snapshot(): List<Bitmap> = lock.withLock { frames.map { it.bitmap } }

    fun clear() {
        lock.withLock {
            frames.forEach { it.bitmap.recycle() }
            frames.clear()
        }
    }

    fun size(): Int = lock.withLock { frames.size }
}
