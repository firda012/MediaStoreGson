package com.example.mediastoregson.viewmodel

import android.net.Uri
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.mediastoregson.data.User
import com.example.mediastoregson.data.UserDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class Event<out T>(private val content: T) {
    private var hasBeenHandled = false

    fun getContentIfNotHandled(): T? {
        return if (hasBeenHandled) {
            null
        } else {
            hasBeenHandled = true
            content
        }
    }
}

data class OperationStatus(
    val message: String,
    val isError: Boolean = false
)

class UserViewModel(
    private val repository: UserDataSource,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scopeOverride: CoroutineScope? = null
) : ViewModel() {

    private val scope: CoroutineScope
        get() = scopeOverride ?: viewModelScope

    private val _users = MutableLiveData<List<User>>(emptyList())
    val users: LiveData<List<User>> get() = _users

    private val _statusEvent = MutableLiveData<Event<OperationStatus>>()
    val statusEvent: LiveData<Event<OperationStatus>> get() = _statusEvent

    private var currentList = mutableListOf<User>()
    private var deletedUser: User? = null
    private val saveMutex = Mutex()
    private var initialLoadJob: Job? = null
    private var hasLoadedOnce = false

    fun isEmpty(): Boolean = currentList.isEmpty()

    private fun emit() {
        _users.value = currentList.sortedByDescending { it.id }
        val snapshot = currentList.toList()
        scope.launch {
            val result = withContext(ioDispatcher) {
                saveMutex.withLock {
                    repository.saveUsers(snapshot)
                }
            }
            result.onFailure { error ->
                _statusEvent.value = Event(
                    OperationStatus(
                        message = error.message ?: "Gagal menyimpan data ke MediaStore",
                        isError = true
                    )
                )
            }
        }
    }

    fun loadUsers(force: Boolean = false) {
        if (hasLoadedOnce && !force) return
        hasLoadedOnce = true
        initialLoadJob = scope.launch {
            val result = withContext(ioDispatcher) {
                repository.loadUsers()
            }
            result.onSuccess { loaded ->
                currentList.clear()
                currentList.addAll(loaded)
                _users.value = currentList.sortedByDescending { it.id }
            }.onFailure { error ->
                _statusEvent.value = Event(
                    OperationStatus(
                        message = error.message ?: "Gagal memuat data dari MediaStore",
                        isError = true
                    )
                )
            }
        }
    }

    fun addOrUpdate(user: User) {
        val index = currentList.indexOfFirst { it.id == user.id }

        if (index >= 0) {
            currentList[index] = user
        } else {
            currentList.add(user)
        }

        emit()
    }

    fun deleteUser(user: User) {
        val index = currentList.indexOfFirst { it.id == user.id }
        if (index == -1) return

        deletedUser = user
        currentList.removeAt(index)
        emit()
    }

    fun undoDelete() {
        val restored = deletedUser
        deletedUser = null
        if (restored != null && currentList.none { it.id == restored.id }) {
            currentList.add(restored)
            emit()
        }
    }

    fun exportToUri(uri: Uri) {
        scope.launch {
            initialLoadJob?.join()
            val snapshot = currentList.toList()
            if (snapshot.isEmpty()) {
                _statusEvent.value = Event(
                    OperationStatus(
                        message = "Data masih kosong, tidak ada data untuk di-export",
                        isError = true
                    )
                )
                return@launch
            }
            val result = withContext(ioDispatcher) {
                repository.exportToUri(uri, snapshot)
            }
            result.onSuccess { exportResult ->
                _statusEvent.value = Event(
                    OperationStatus(
                        "Export berhasil: ${exportResult.count} data (${exportResult.bytesWritten} B)"
                    )
                )
            }.onFailure { error ->
                _statusEvent.value = Event(
                    OperationStatus(
                        message = error.message ?: "Export gagal",
                        isError = true
                    )
                )
            }
        }
    }

    fun importFromUri(uri: Uri) {
        scope.launch {
            initialLoadJob?.join()
            val result = withContext(ioDispatcher) {
                repository.importFromUri(uri)
            }
            result.onSuccess { imported ->
                if (imported.isEmpty()) {
                    _statusEvent.value = Event(
                        OperationStatus(
                            message = "File JSON tidak berisi data user",
                            isError = true
                        )
                    )
                    return@onSuccess
                }
                currentList.clear()
                currentList.addAll(imported)
                emit()
                _statusEvent.value = Event(
                    OperationStatus("Import Replace berhasil (${imported.size} data)")
                )
            }.onFailure { error ->
                _statusEvent.value = Event(
                    OperationStatus(
                        message = error.message ?: "Import gagal",
                        isError = true
                    )
                )
            }
        }
    }

    fun mergeImport(uri: Uri) {
        scope.launch {
            initialLoadJob?.join()
            val result = withContext(ioDispatcher) {
                repository.importFromUri(uri)
            }
            result.onSuccess { importedList ->
                if (importedList.isEmpty()) {
                    _statusEvent.value = Event(
                        OperationStatus(
                            message = "File JSON tidak berisi data user",
                            isError = true
                        )
                    )
                    return@onSuccess
                }

                val existingMap = currentList.associateBy { it.id }.toMutableMap()
                var addedCount = 0
                for (user in importedList) {
                    if (!existingMap.containsKey(user.id)) {
                        existingMap[user.id] = user
                        addedCount++
                    }
                }

                if (addedCount > 0) {
                    currentList.clear()
                    currentList.addAll(existingMap.values)
                    emit()
                    _statusEvent.value = Event(
                        OperationStatus("Import Merge berhasil ($addedCount data baru ditambahkan)")
                    )
                } else {
                    _statusEvent.value = Event(
                        OperationStatus("Import Merge selesai: semua ${importedList.size} data sudah ada")
                    )
                }
            }.onFailure { error ->
                _statusEvent.value = Event(
                    OperationStatus(
                        message = error.message ?: "Import gagal",
                        isError = true
                    )
                )
            }
        }
    }
}
