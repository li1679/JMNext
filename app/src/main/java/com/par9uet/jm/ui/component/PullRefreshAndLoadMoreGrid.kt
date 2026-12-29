package com.par9uet.jm.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey

@Composable
fun <T : Any> PullRefreshAndLoadMoreGrid(
    modifier: Modifier = Modifier,
    lazyPagingItems: LazyPagingItems<T>,
    key: ((item: T) -> Any)?,
    columns: GridCells,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(16.dp, Alignment.Top),
    horizontalArrangement: Arrangement.HorizontalOrVertical = Arrangement.spacedBy(12.dp),
    contentPadding: PaddingValues = PaddingValues(16.dp),
    itemVisible: (item: T) -> Boolean = { true },
    enablePullRefresh: Boolean = true,
    state: LazyGridState = rememberLazyGridState(),
    header: (@Composable () -> Unit)? = null,
    onRefresh: (() -> Unit)? = null,
    emptyMessage: String = "暂无内容",
    skeleton: (@Composable () -> Unit)? = null,
    itemContent: @Composable (item: T) -> Unit,
) {
    val refresh = lazyPagingItems.loadState.refresh
    val append = lazyPagingItems.loadState.append
    val count = lazyPagingItems.itemCount
    val refreshAction: () -> Unit = onRefresh ?: lazyPagingItems::refresh
    val grid: @Composable () -> Unit = {
        LazyVerticalGrid(
            modifier = Modifier.fillMaxSize(),
            columns = columns,
            state = state,
            verticalArrangement = verticalArrangement,
            horizontalArrangement = horizontalArrangement,
            contentPadding = contentPadding,
        ) {
            if (header != null) item(key = "grid-header", span = { GridItemSpan(maxLineSpan) }) { header() }
            if (refresh is LoadState.Loading && count == 0) {
                if (skeleton != null) {
                    items(12, contentType = { "skeleton" }) { skeleton() }
                } else item(span = { GridItemSpan(maxLineSpan) }) { GridProgress() }
            }
            // Refresh errors must remain visible even on lists without a custom header.
            if (refresh is LoadState.Error) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    GridMessage(refresh.error.message ?: "加载失败", lazyPagingItems::retry)
                }
            }
            items(count, key = key?.let { lazyPagingItems.itemKey(it) }, contentType = { "content" }) { index ->
                val item = lazyPagingItems[index]
                if (item != null && itemVisible(item)) itemContent(item)
            }
            if (refresh is LoadState.NotLoading) when (append) {
                is LoadState.Loading -> item(span = { GridItemSpan(maxLineSpan) }) { GridProgress() }
                is LoadState.Error -> item(span = { GridItemSpan(maxLineSpan) }) {
                    GridMessage(append.error.message ?: "下一页加载失败", lazyPagingItems::retry)
                }
                is LoadState.NotLoading -> if (append.endOfPaginationReached && count == 0) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        GridMessage(emptyMessage)
                    }
                }
            }
        }
    }
    if (enablePullRefresh) {
        PullToRefreshBox(
            isRefreshing = refresh is LoadState.Loading && count > 0,
            onRefresh = refreshAction,
            modifier = modifier,
        ) { grid() }
    } else Box(modifier) { grid() }
}

@Composable
private fun GridProgress() {
    Box(Modifier.fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun GridMessage(message: String, retry: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            message,
            textAlign = TextAlign.Center,
            color = if (retry == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (retry != null) Button(onClick = retry) { Text("重试") }
    }
}
