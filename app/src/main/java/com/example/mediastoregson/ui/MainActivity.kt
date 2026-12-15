package com.example.mediastoregson.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.mediastoregson.R
import com.example.mediastoregson.data.User
import com.example.mediastoregson.data.UserRepository
import com.example.mediastoregson.databinding.ActivityMainBinding
import com.example.mediastoregson.viewmodel.UserViewModel
import com.example.mediastoregson.viewmodel.UserViewModelFactory
import com.google.android.material.snackbar.Snackbar

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var viewModel: UserViewModel
    private lateinit var adapter: UserAdapter
    private var editingUser: User? = null

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions.values.all { it }
        if (granted) {
            viewModel.loadUsers()
        } else {
            Toast.makeText(
                this,
                "Izin penyimpanan diperlukan untuk menyimpan ke Documents/MyApp",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let {
            viewModel.exportToUri(it)
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            showImportDialog(it)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val repository = UserRepository(this)
        val factory = UserViewModelFactory(repository)
        viewModel = ViewModelProvider(this, factory)[UserViewModel::class.java]

        adapter = UserAdapter(
            onEdit = { user ->
                editingUser = user
                binding.etId.setText(user.id)
                binding.etName.setText(user.name)
                binding.etEmail.setText(user.email)
                binding.btnAdd.text = getString(R.string.update)
            },
            onDelete = { user ->
                if (editingUser?.id == user.id) {
                    resetForm()
                }
                viewModel.deleteUser(user)
                Snackbar.make(binding.root, "User deleted", Snackbar.LENGTH_LONG)
                    .setAction("Undo") {
                        viewModel.undoDelete()
                    }
                    .show()
            }
        )

        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter

        viewModel.users.observe(this) { users ->
            adapter.submitList(users)
        }

        viewModel.statusEvent.observe(this) { event ->
            event.getContentIfNotHandled()?.let { status ->
                if (status.isError) {
                    AlertDialog.Builder(this)
                        .setTitle("Operasi Gagal")
                        .setMessage(status.message)
                        .setPositiveButton("OK", null)
                        .show()
                } else {
                    Toast.makeText(this, status.message, Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.btnAdd.setOnClickListener {
            val name = binding.etName.text.toString().trim()
            val email = binding.etEmail.text.toString().trim()

            if (name.isEmpty() || email.isEmpty()) {
                Toast.makeText(this, "Nama dan Email harus diisi", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val user = if (editingUser != null) {
                User(id = editingUser!!.id, name = name, email = email)
            } else {
                User(name = name, email = email)
            }

            viewModel.addOrUpdate(user)
            resetForm()
        }

        binding.btnExport.setOnClickListener {
            if (viewModel.isEmpty()) {
                Toast.makeText(
                    this,
                    "Data masih kosong, tambahkan data terlebih dahulu",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            exportLauncher.launch("user.json")
        }

        binding.btnImport.setOnClickListener {
            importLauncher.launch(arrayOf("*/*"))
        }

        if (ensureLegacyStoragePermissionIfNeeded()) {
            viewModel.loadUsers()
        }
    }

    private fun resetForm() {
        binding.etId.setText("")
        binding.etName.setText("")
        binding.etEmail.setText("")
        binding.btnAdd.text = getString(R.string.add)
        editingUser = null
    }

    private fun ensureLegacyStoragePermissionIfNeeded(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return true
        }
        val needed = arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        return if (needed.isEmpty()) {
            true
        } else {
            storagePermissionLauncher.launch(needed.toTypedArray())
            false
        }
    }

    private fun showImportDialog(uri: Uri) {
        AlertDialog.Builder(this)
            .setTitle("Import Data")
            .setMessage("Pilih mode import:")
            .setPositiveButton("Merge") { _, _ ->
                viewModel.mergeImport(uri)
            }
            .setNegativeButton("Replace") { _, _ ->
                viewModel.importFromUri(uri)
            }
            .setNeutralButton("Batal", null)
            .show()
    }
}
