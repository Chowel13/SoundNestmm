/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.automix

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Binary persistence codec for [TrackAnalysis] (extracted for SRP).
 */
object TrackAnalysisCodec {
    const val VERSION = 4_10

    fun write(analysis: TrackAnalysis, out: OutputStream) {
        val o = DataOutputStream(out)
        o.writeInt(VERSION)
        o.writeDouble(analysis.duration)
        o.writeDouble(analysis.contentStart)
        o.writeDouble(analysis.contentEnd)
        o.writeDouble(analysis.loudnessDb)
        o.writeInt(analysis.key)
        o.writeDouble(analysis.keyStrength)
        o.writeDouble(analysis.bpm)
        o.writeBoolean(analysis.steady)
        writeGrid(o, analysis.head)
        writeGrid(o, analysis.tail)
        o.writeInt(analysis.beats.size)
        analysis.beats.forEach(o::writeDouble)
        o.writeInt(analysis.bars)
        analysis.barStarts.forEach(o::writeDouble)
        for (a in listOf(analysis.barDb, analysis.barLowDb, analysis.barHighDb, analysis.barCentre, analysis.barNovelty)) {
            a.forEach(o::writeFloat)
        }
        o.writeInt(analysis.phraseOffset)
        o.writeBoolean(analysis.stereo)
        o.writeDouble(analysis.headDown)
        o.writeDouble(analysis.tailDown)
        o.writeUTF(analysis.note.take(2000))
        for (bar in 0 until analysis.bars) o.writeFloat(analysis.barVocalRisk.getOrElse(bar) { 0f })
        o.writeUTF(analysis.audioKey)
        for (bar in 0 until analysis.bars) o.writeFloat(analysis.barBassDb.getOrElse(bar) { -60f })
        writePhase(o, analysis.headPhase)
        writePhase(o, analysis.tailPhase)
        o.writeFloat(analysis.headMetre)
        o.writeFloat(analysis.tailMetre)
        o.writeInt(analysis.modelBeats.size)
        analysis.modelBeats.forEach(o::writeDouble)
        o.writeInt(analysis.barDownConfidence.size)
        analysis.barDownConfidence.forEach(o::writeFloat)
        o.flush()
    }

    fun read(input: InputStream): TrackAnalysis? {
        val i = DataInputStream(input)
        if (i.readInt() != VERSION) return null
        val duration = i.readDouble()
        val cs = i.readDouble()
        val ce = i.readDouble()
        val loud = i.readDouble()
        val key = i.readInt()
        val ks = i.readDouble()
        val bpm = i.readDouble()
        val steady = i.readBoolean()
        val head = readGrid(i)
        val tail = readGrid(i)
        val beats = DoubleArray(i.readInt()) { i.readDouble() }
        val n = i.readInt()
        val starts = DoubleArray(n) { i.readDouble() }
        val arrays = List(5) { FloatArray(n) { i.readFloat() } }
        val phrase = i.readInt()
        val stereo = i.readBoolean()
        val headDown = i.readDouble()
        val tailDown = i.readDouble()
        val note = i.readUTF()
        val vocal = FloatArray(n) { i.readFloat() }
        val audioKey = i.readUTF()
        val bass = FloatArray(n) { i.readFloat() }
        val headPhase = readPhase(i)
        val tailPhase = readPhase(i)
        val headMetre = i.readFloat()
        val tailMetre = i.readFloat()
        val modelBeats = DoubleArray(i.readInt()) { i.readDouble() }
        val barDown = FloatArray(i.readInt()) { i.readFloat() }
        return TrackAnalysis(
            duration = duration,
            contentStart = cs,
            contentEnd = ce,
            loudnessDb = loud,
            key = key,
            keyStrength = ks,
            bpm = bpm,
            steady = steady,
            head = head,
            tail = tail,
            beats = beats,
            barStarts = starts,
            barDb = arrays[0],
            barLowDb = arrays[1],
            barHighDb = arrays[2],
            barCentre = arrays[3],
            barNovelty = arrays[4],
            phraseOffset = phrase,
            stereo = stereo,
            headDown = headDown,
            tailDown = tailDown,
            note = note,
            barVocalRisk = vocal,
            audioKey = audioKey,
            barBassDb = bass,
            headPhase = headPhase,
            tailPhase = tailPhase,
            headMetre = headMetre,
            tailMetre = tailMetre,
            modelBeats = modelBeats,
            barDownConfidence = barDown,
        )
    }

    private fun writePhase(o: DataOutputStream, p: PhaseStats?) {
        o.writeBoolean(p != null)
        if (p != null) {
            o.writeLong(p.medianUs)
            o.writeLong(p.p95Us)
        }
    }

    private fun readPhase(i: DataInputStream): PhaseStats? =
        if (!i.readBoolean()) null else PhaseStats(i.readLong(), i.readLong())

    private fun writeGrid(o: DataOutputStream, g: Grid?) {
        o.writeBoolean(g != null)
        if (g != null) {
            o.writeDouble(g.first)
            o.writeDouble(g.period)
            o.writeInt(g.count)
            o.writeDouble(g.steadiness)
            o.writeDouble(g.driftMs)
            o.writeDouble(g.contrast)
        }
    }

    private fun readGrid(i: DataInputStream): Grid? =
        if (!i.readBoolean()) null else Grid(
            i.readDouble(),
            i.readDouble(),
            i.readInt(),
            i.readDouble(),
            i.readDouble(),
            i.readDouble(),
        )
}
