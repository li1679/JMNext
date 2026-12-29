package com.par9uet.jm.ui.feature.user

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.Comment
import com.par9uet.jm.ui.component.CommentSkeleton
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.PullRefreshAndLoadMoreGrid
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun UserHistoryCommentScreen(userViewModel: UserViewModel = koinActivityViewModel()) {
    val pages = userViewModel.historyCommentPager.collectAsLazyPagingItems()
    val nav = LocalMainNavController.current
    CommonScaffold(title = "我的评论") {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val panel = Modifier.widthIn(max = 700.dp).fillMaxSize()
            if (pages.loadState.refresh is LoadState.Loading && pages.itemCount == 0) {
                LazyColumn(
                    panel, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
                ) { items(6) { CommentSkeleton() } }
            } else {
                PullRefreshAndLoadMoreGrid(
                    modifier = panel,
                    lazyPagingItems = pages,
                    key = { "${it.comicId}:${it.sourceChapterId}:${it.id}:${it.time}:${it.content.hashCode()}" },
                    columns = GridCells.Fixed(1), contentPadding = PaddingValues(16.dp)
                ) { item ->
                    Comment(
                        comment = item, showSource = true,
                        onClick = if (item.comicId > 0) {
                            { nav.navigate("comicDetail/${item.comicId}") { launchSingleTop = true } }
                        } else null
                    )
                }
            }
        }
    }
}
