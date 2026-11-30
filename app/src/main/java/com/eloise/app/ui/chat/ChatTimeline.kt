package com.eloise.app.ui.chat

import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.ui.theme.GlassPanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** A view window over the live session. Message ownership and model context stay in the coordinator. */
@Composable
internal fun ChatTimeline(
    sessionId:String,
    messages:List<ConversationBubble>,
    modifier:Modifier=Modifier,
    listState:LazyListState?=null,
    visible:Boolean=true,
    actionsExpanded:Boolean=false,
    content:@Composable (ConversationBubble)->Unit
) = key(sessionId) {
    val list=listState ?: rememberLazyListState()
    val scope=rememberCoroutineScope()
    var following by rememberSaveable{mutableStateOf(true)}
    // Null keeps a sliding recent window. Freeze its oldest ID as soon as the user browses history.
    var oldestId by rememberSaveable{mutableStateOf<String?>(null)}
    var actionsPinnedWindow by rememberSaveable{mutableStateOf(false)}
    var userScrolling by remember{mutableStateOf(false)}
    var automaticScroll by remember{mutableStateOf(false)}
    val recentStart=(messages.size-PAGE_SIZE).coerceAtLeast(0)
    val start=oldestId?.let{id->messages.indexOfFirst{it.id==id}.takeIf{it>=0}} ?: recentStart
    val window=messages.subList(start,messages.size)
    val currentOldest by rememberUpdatedState(window.firstOrNull()?.id)
    val scrollConnection=remember(list) { object:NestedScrollConnection {
        override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset {
            if(source==NestedScrollSource.UserInput && available.y!=0f) {
                if(oldestId==null)oldestId=currentOldest
                following=false;userScrolling=true
            }
            return Offset.Zero
        }
    } }
    LaunchedEffect(list) {
        snapshotFlow{list.isScrollInProgress to automaticScroll}.collectLatest{(scrolling,automatic)->
            // Also honor accessibility/keyboard scrolls, which may not dispatch nested touch scrolls.
            if(scrolling && !automatic) {
                if(oldestId==null)oldestId=currentOldest
                following=false;userScrolling=true
            }
            if(!scrolling && userScrolling) {
                following=!list.canScrollForward
                // Accessibility may briefly visit the newest item while searching for an older one.
                // Keep expanded pages until the explicit jump action or a new session.
                userScrolling=false
            }
        }
    }
    // Expanding message actions temporarily suspends movement, without losing
    // the user's bottom-follow intent once the actions are closed.
    LaunchedEffect(actionsExpanded){
        if(actionsExpanded && oldestId==null){oldestId=currentOldest;actionsPinnedWindow=true}
        else if(!actionsExpanded && actionsPinnedWindow){
            if(following)oldestId=null
            actionsPinnedWindow=false
        }
    }
    val enabled by rememberUpdatedState(visible && !actionsExpanded)
    val lastIndex by rememberUpdatedState(window.size-1+(if(start>0)1 else 0))
    val newest by rememberUpdatedState(messages.lastOrNull()?.let{it.id to it.text})
    LaunchedEffect(list) {
        snapshotFlow {
            val layout=list.layoutInfo
            val last=layout.visibleItemsInfo.lastOrNull()
            TimelineFollowState(enabled && following,newest,lastIndex,list.isScrollInProgress,
                layout.totalItemsCount,layout.viewportEndOffset,last?.key,last?.index,last?.offset,last?.size,list.canScrollForward)
        }.collect { state ->
            // A new message/text can arrive before LazyColumn has measured it.
            // Observe the resulting item size/position too, then finish at the
            // actual bottom (including long streamed replies and list padding).
            if(state.enabled && state.newest!=null && !state.scrolling && state.lastIndex>=0 &&
                state.itemCount>state.lastIndex && state.canScrollForward) {
                // A layout snapshot may be delivered synchronously from measure.
                // Never force another remeasure from that same layout pass.
                withFrameNanos { }
                if(!enabled || !following || list.isScrollInProgress || lastIndex<0 ||
                    list.layoutInfo.totalItemsCount<=lastIndex)return@collect
                automaticScroll=true
                try{list.scrollToItem(lastIndex,Int.MAX_VALUE)}
                catch(cancelled:CancellationException){currentCoroutineContext().ensureActive()}
                finally{automaticScroll=false}
            }
        }
    }
    if(visible)BoxWithConstraints(modifier.testTag("chat-timeline")) {
        LazyColumn(state=list,reverseLayout=false,
            modifier=Modifier.fillMaxSize().nestedScroll(scrollConnection).testTag("chat-message-list"),
            contentPadding=PaddingValues(horizontal=if(maxWidth < 360.dp)16.dp else 20.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(14.dp,Alignment.Top)) {
            if(start>0)item(key="load-earlier",contentType="navigation") {
                TextButton(onClick={
                    val anchor=list.layoutInfo.visibleItemsInfo.firstOrNull{it.key.toString().startsWith("message:")}
                    val newStart=(start-PAGE_SIZE).coerceAtLeast(0)
                    following=false;oldestId=messages[newStart].id
                    val anchorId=anchor?.key?.toString()?.removePrefix("message:")
                    val index=messages.indexOfFirst{it.id==anchorId}-newStart+(if(newStart>0)1 else 0)
                    if(anchor!=null && index>=0) {
                        automaticScroll=true
                        scope.launch {
                            try {
                                withFrameNanos { }
                                list.scrollToItem(index,-anchor.offset)
                            }finally{automaticScroll=false}
                        }
                    }
                },modifier=Modifier.fillMaxWidth().testTag("chat-load-earlier")){Text("更早消息")}
            }
            items(window,key={"message:${it.id}"},contentType={"message"}){bubble->
                Box(Modifier.fillMaxWidth().testTag("timeline-message-${bubble.id}")){content(bubble)}
            }
        }
        if(!following && messages.isNotEmpty())GlassPanel(
            Modifier.align(Alignment.BottomEnd).padding(end=24.dp,bottom=12.dp).size(42.dp),radius=21) {
            IconButton(onClick={scope.launch{
                list.stopScroll()
                oldestId=null;userScrolling=false;following=true;automaticScroll=true
                try{list.scrollToItem(minOf(PAGE_SIZE,messages.size)-1+(if(messages.size>PAGE_SIZE)1 else 0),Int.MAX_VALUE)}finally{automaticScroll=false}
            }},modifier=Modifier.fillMaxSize().testTag("chat-jump-latest")) {
                Icon(Icons.Default.KeyboardArrowDown,contentDescription="回到最新")
            }
        }
    }
}

private const val PAGE_SIZE=40

private data class TimelineFollowState(val enabled:Boolean,val newest:Pair<String,String>?,val lastIndex:Int,
    val scrolling:Boolean,val itemCount:Int,val viewportEnd:Int,val visibleLastKey:Any?,val visibleLastIndex:Int?,
    val visibleLastOffset:Int?,val visibleLastSize:Int?,val canScrollForward:Boolean)
