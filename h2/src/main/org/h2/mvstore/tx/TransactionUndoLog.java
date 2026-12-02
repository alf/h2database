/*
 * Copyright 2004-2026 H2 Group. Multiple-Licensed under the MPL 2.0,
 * and the EPL 1.0 (https://h2database.com/html/license.html).
 * Initial Developer: H2 Group
 */
package org.h2.mvstore.tx;

import java.util.List;

import org.h2.mvstore.MVMap;
import org.h2.mvstore.MVStore;
import org.h2.mvstore.RootReference;

/**
 * The undo log of one transaction. Changes to persistent maps are logged in a
 * persistent map, which recovery reads after a restart. Changes to volatile
 * maps are logged in a volatile map, opened on the first such change: the
 * changes it describes are never written to the file, so there is nothing to
 * undo after a restart, and its entries need not be written either. Keys share
 * one sequence across the two maps.
 */
final class TransactionUndoLog {

    /**
     * The prefix for the names of the volatile maps. It must not start with
     * {@link TransactionStore#UNDO_LOG_NAME_PREFIX}, which recovery reads.
     */
    static final String VOLATILE_NAME_PREFIX = "volatileUndoLog.";

    private final MVStore store;

    private final MVMap.Builder<Long, Record<?,?>> builder;

    private final int transactionId;

    /**
     * The entries for changes to persistent maps.
     */
    final MVMap<Long, Record<?,?>> persistent;

    /**
     * The entries for changes to volatile maps, or null before the first one.
     */
    private MVMap<Long, Record<?,?>> volatileLog;

    TransactionUndoLog(MVStore store, MVMap.Builder<Long, Record<?,?>> builder, int transactionId,
            MVMap<Long, Record<?,?>> persistent) {
        this.store = store;
        this.builder = builder;
        this.transactionId = transactionId;
        this.persistent = persistent;
    }

    /**
     * Append an entry.
     *
     * @param undoKey the key, higher than any in either map
     * @param record the entry
     * @param ofVolatileMap whether the entry describes a change to a volatile map
     */
    void append(long undoKey, Record<?,?> record, boolean ofVolatileMap) {
        MVMap<Long, Record<?,?>> log = persistent;
        if (ofVolatileMap) {
            if (volatileLog == null) {
                volatileLog = store.openMap(VOLATILE_NAME_PREFIX + transactionId, builder);
                volatileLog.setVolatile(true);
            }
            log = volatileLog;
        }
        log.append(undoKey, record);
    }

    /**
     * The map holding the entry with the given key, which rollback operates on.
     *
     * @param undoKey the key
     * @return the volatile map if it holds the key, else the persistent one
     */
    MVMap<Long, Record<?,?>> holding(Long undoKey) {
        return volatileLog != null && volatileLog.containsKey(undoKey) ? volatileLog : persistent;
    }

    Record<?,?> get(Long undoKey) {
        return holding(undoKey).get(undoKey);
    }

    /**
     * Get the greatest key that is at most the given one, in either map.
     *
     * @param undoKey the key
     * @return the key, or null if there is none
     */
    Long floorKey(Long undoKey) {
        Long floor = persistent.floorKey(undoKey);
        if (volatileLog != null) {
            Long volatileFloor = volatileLog.floorKey(undoKey);
            if (volatileFloor != null && (floor == null || volatileFloor > floor)) {
                floor = volatileFloor;
            }
        }
        return floor;
    }

    /**
     * Remove the last entry, from whichever map holds it.
     */
    void trimLast() {
        MVMap<Long, Record<?,?>> log = persistent;
        if (volatileLog != null) {
            Long last = persistent.lastKey();
            Long lastVolatile = volatileLog.lastKey();
            if (lastVolatile != null && (last == null || lastVolatile > last)) {
                log = volatileLog;
            }
        }
        log.trimLast();
    }

    boolean isEmpty() {
        return persistent.isEmpty() && (volatileLog == null || volatileLog.isEmpty());
    }

    /**
     * The maps to read every entry from, the persistent one first.
     *
     * @return the maps
     */
    List<MVMap<Long, Record<?,?>>> maps() {
        return volatileLog == null ? List.of(persistent) : List.of(persistent, volatileLog);
    }

    void clear() {
        persistent.clear();
        if (volatileLog != null) {
            volatileLog.clear();
        }
    }

    /**
     * Put the root references of both maps into the array: the persistent
     * map's at the given index, the volatile map's that many places later.
     *
     * @param rootReferences the array
     * @param index the index for the persistent map
     * @param volatileIndex the index for the volatile map
     * @return false if a snapshot is not possible, because a map's append
     *         buffer can't be flushed from a non-owning thread
     */
    boolean collectRootReferences(RootReference<Long, Record<?,?>>[] rootReferences, int index,
            int volatileIndex) {
        RootReference<Long, Record<?,?>> rootReference = persistent.getRoot();
        if (rootReference.needFlush()) {
            return false;
        }
        rootReferences[index] = rootReference;
        if (volatileLog != null) {
            rootReference = volatileLog.getRoot();
            if (rootReference.needFlush()) {
                return false;
            }
            rootReferences[volatileIndex] = rootReference;
        }
        return true;
    }
}
