package com.riyadm.vidkiln.engine

object Native {
    init { System.loadLibrary("vidkiln") }

    @JvmStatic external fun chainNew(): Long
    @JvmStatic external fun chainFree(h: Long)
    @JvmStatic external fun chainReset(h: Long)
    @JvmStatic external fun chainLatency(h: Long): Int
    @JvmStatic external fun chainConfigure(h: Long, params: FloatArray)
    @JvmStatic external fun chainRun(h: Long, io: FloatArray, frames: Int)
    @JvmStatic external fun paramCount(): Int
    @JvmStatic external fun stretchNew(): Long
    @JvmStatic external fun stretchFree(h: Long)
    @JvmStatic external fun stretchReset(h: Long)
    @JvmStatic external fun stretchPitch(h: Long, semis: Float, formant: Float)
    @JvmStatic external fun stretchInLatency(h: Long): Int
    @JvmStatic external fun stretchOutLatency(h: Long): Int
    @JvmStatic external fun stretchRun(h: Long, input: FloatArray, nIn: Int, output: FloatArray, nOut: Int)
    @JvmStatic external fun splitNew(): Long
    @JvmStatic external fun splitFree(h: Long)
    @JvmStatic external fun splitLatency(): Int
    @JvmStatic external fun splitRun(h: Long, input: FloatArray, frames: Int, vocal: FloatArray, music: FloatArray)
    @JvmStatic external fun beats(mono: FloatArray, rate: Int, sensitivity: Float): FloatArray?
    @JvmStatic external fun motion(prev: ByteArray, cur: ByteArray, w: Int, h: Int, box: FloatArray, out: FloatArray): Boolean
    @JvmStatic external fun gifNew(path: String, w: Int, h: Int, transparent: Boolean): Long
    @JvmStatic external fun gifAdd(h: Long, argb: IntArray, delayCs: Int)
    @JvmStatic external fun gifEnd(h: Long): Boolean
}
