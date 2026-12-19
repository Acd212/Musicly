package com.alvaro.musicly

import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import com.alvaro.musicly.ui.common.BaseActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.alvaro.musicly.data.download.DownloadItem
import com.alvaro.musicly.data.download.isActive
import com.alvaro.musicly.databinding.ActivityDownloadsBinding
import com.alvaro.musicly.ui.downloads.DownloadAdapter
import com.alvaro.musicly.ui.downloads.DownloadsViewModel
import kotlinx.coroutines.launch

class DownloadsActivity : BaseActivity() {

    private lateinit var binding: ActivityDownloadsBinding
    private val viewModel: DownloadsViewModel by viewModels()
    private lateinit var adapter: DownloadAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDownloadsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_downloads)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_clear_downloads -> {
                    viewModel.clearFinished()
                    true
                }
                R.id.action_pause_downloads -> {
                    viewModel.pauseAll()
                    true
                }
                R.id.action_resume_downloads -> {
                    viewModel.resumeAll()
                    true
                }
                else -> false
            }
        }

        adapter = DownloadAdapter(::onAction, ::onPause)
        binding.downloadList.adapter = adapter

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.downloads.collect { items ->
                    adapter.submitList(items)
                    binding.emptyDownloads.visibility =
                        if (items.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun onPause(item: DownloadItem) {
        viewModel.pause(item.id)
    }

    private fun onAction(item: DownloadItem) {
        when {
            item.status.isActive() -> viewModel.cancel(item.id)
            item.status == com.alvaro.musicly.data.download.DownloadStatus.PAUSED ->
                viewModel.resume(item.id)
            item.status == com.alvaro.musicly.data.download.DownloadStatus.FAILED ||
                item.status == com.alvaro.musicly.data.download.DownloadStatus.CANCELLED ->
                viewModel.retry(item.id)
            else -> viewModel.remove(item.id)
        }
    }
}
