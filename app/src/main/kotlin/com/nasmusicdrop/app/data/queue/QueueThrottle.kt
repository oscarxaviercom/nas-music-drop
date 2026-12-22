package com.nasmusicdrop.app.data.queue

import com.nasmusicdrop.app.data.model.QueueItem
import java.util.concurrent.ConcurrentHashMap

/**
 * Limita la frecuencia con la que el progreso de un elemento de la cola llega a la lista observable.
 *
 * Regla: se emite si cambia el porcentaje, o si solo cambia el texto y han pasado al menos
 * [minIntervalMs] desde la última emisión. Los cambios de estado (etapa nueva) deben llamar a [reset]
 * y emitirse siempre.
 */
class ProgressThrottle(
    private val minIntervalMs: Long = 250L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private class State(@Volatile var percent: Int, @Volatile var text: String, @Volatile var atMs: Long)

    private val states = ConcurrentHashMap<String, State>()

    /** Registra una emisión incondicional (cambio de etapa o estado). */
    fun reset(id: String, percent: Int, text: String) {
        states[id] = State(percent, text, clock())
    }

    /** Devuelve true si esta actualización de progreso debe propagarse. */
    fun shouldEmit(id: String, percent: Int, text: String): Boolean {
        val now = clock()
        val st = states[id]
        if (st == null) {
            states[id] = State(percent, text, now)
            return true
        }
        val percentChanged = percent != st.percent
        val textChanged = text != st.text
        if (!percentChanged && !textChanged) return false
        if (percentChanged || now - st.atMs >= minIntervalMs) {
            st.percent = percent
            st.text = text
            st.atMs = now
            return true
        }
        return false
    }

    fun clear(id: String) {
        states.remove(id)
    }
}

/**
 * Firma barata (sin crear cadenas) de los campos de la cola que se persisten a disco.
 * El progreso NO forma parte de la firma: un cambio de porcentaje no reescribe `queue_state.json`.
 * Debe cubrir exactamente los mismos campos que la firma textual anterior.
 */
fun queuePersistenceSignature(list: List<QueueItem>): Long {
    var h = 1125899906842597L
    h = 31 * h + list.size
    for (it in list) {
        h = 31 * h + it.id.hashCode()
        h = 31 * h + it.status.ordinal
        h = 31 * h + it.videoId.hashCode()
        h = 31 * h + it.title.hashCode()
        h = 31 * h + it.artist.hashCode()
        h = 31 * h + it.album.hashCode()
        h = 31 * h + (it.errorMessage?.hashCode() ?: 0)
        h = 31 * h + (it.lyrics?.hashCode() ?: 0)
        h = 31 * h + (if (it.isUserEdited) 1 else 0)
        h = 31 * h + (if (it.isLyricsUserEdited) 1 else 0)
        h = 31 * h + it.startTimeSeconds.hashCode()
        h = 31 * h + it.endTimeSeconds.hashCode()
    }
    return h
}
