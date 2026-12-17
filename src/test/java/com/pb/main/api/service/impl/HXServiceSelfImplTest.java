package com.pb.main.api.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.pb.main.data.entity.TbBlackUser;
import com.pb.main.data.entity.TbFriend;
import com.pb.main.data.entity.TbHxUser;
import com.pb.main.data.entity.TbUser;
import com.pb.main.data.service.ITbBlackUserService;
import com.pb.main.data.service.ITbFriendService;
import com.pb.main.data.service.ITbHxUserService;
import com.pb.main.data.service.ITbUserService;
import com.pb.main.im.service.IMService;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class HXServiceSelfImplTest {

    @InjectMocks
    private HXServiceSelfImpl service;

    @Mock
    private ITbHxUserService hxUserService;

    @Mock
    private ITbFriendService friendService;

    @Mock
    private ITbBlackUserService blackUserService;

    @Mock
    private ITbUserService userService;

    @Mock
    private IMService imService;

    @Test
    public void registrationCreatesLocalCompatibilityAccount() {
        TbUser user = new TbUser().setId("alice").setUserName("Alice");

        assertTrue(service.userRegister(user));

        ArgumentCaptor<TbHxUser> saved = ArgumentCaptor.forClass(TbHxUser.class);
        verify(hxUserService).save(saved.capture());
        assertEquals("alice", saved.getValue().getAccount());
        assertEquals("CHANGE_ME_COMPAT_PASSWORD", saved.getValue().getPassword());
        assertEquals("Alice", saved.getValue().getNickName());
        assertEquals("alice", saved.getValue().getHxUuid());
        assertNotNull(saved.getValue().getCreateDate());
        assertNull(saved.getValue().getCustomerId());
        verifyZeroInteractions(friendService, imService);
    }

    @Test
    public void registrationUpdatesExistingRowAndPreservesMetadata() {
        Date created = new Date(1234);
        TbHxUser existing = new TbHxUser().setId("row-id").setAccount("alice")
                .setCustomerId("old-customer").setCreateDate(created).setHxUuid("old-hx-uuid");
        when(hxUserService.getHxUser("alice")).thenReturn(existing);

        assertTrue(service.userRegister(new TbUser().setId("alice").setUserName("New Alice")));

        verify(hxUserService).updateById(existing);
        verify(hxUserService, never()).save(any(TbHxUser.class));
        assertEquals("row-id", existing.getId());
        assertEquals("New Alice", existing.getNickName());
        assertEquals("CHANGE_ME_COMPAT_PASSWORD", existing.getPassword());
        assertEquals("alice", existing.getHxUuid());
        assertEquals("old-customer", existing.getCustomerId());
        assertEquals(created, existing.getCreateDate());
    }

    @Test
    public void friendOperationsDelegateAndReportFailures() {
        assertTrue(service.addFriend("alice", "bob"));
        assertTrue(service.moveFriend("alice", "bob"));
        verify(friendService).addFriend("alice", "bob");
        verify(friendService).moveFriend("alice", "bob");

        doThrow(new IllegalStateException("unavailable")).when(friendService).addFriend("alice", "bob");
        doThrow(new IllegalStateException("unavailable")).when(friendService).moveFriend("alice", "bob");
        assertFalse(service.addFriend("alice", "bob"));
        assertFalse(service.moveFriend("alice", "bob"));
    }

    @Test
    public void textMessagesUseSelfImAndReportExceptions() {
        assertTrue(service.sendMsg("alice", "bob", "hello"));
        verify(imService).sendPeerMessage("alice", "bob", 1, "hello", null, null, null, null, null);

        when(imService.sendPeerMessage("alice", "bob", 1, "hello", null, null, null, null, null))
                .thenThrow(new IllegalStateException("unavailable"));
        assertFalse(service.sendMsg("alice", "bob", "hello"));
    }

    @Test
    public void systemMessagesPreserveSelfImResultAndHandleExceptions() {
        when(imService.sendSysMsg("bob", "notice")).thenReturn(true, false)
                .thenThrow(new IllegalStateException("unavailable"));

        assertTrue(service.sendSysMsg("bob", "notice"));
        assertFalse(service.sendSysMsg("bob", "notice"));
        assertFalse(service.sendSysMsg("bob", "notice"));
    }

    @Test
    public void passwordResetUpdatesOnlyExistingLocalAccount() {
        TbHxUser existing = new TbHxUser().setId("row-id").setPassword("old-password");
        when(hxUserService.getHxUser("alice")).thenReturn(existing);

        assertTrue(service.changeUserPassword("alice"));
        assertTrue(service.changeUserPassword("missing"));

        assertEquals("CHANGE_ME_COMPAT_PASSWORD", existing.getPassword());
        verify(hxUserService).updateById(existing);
        verify(hxUserService, never()).save(any(TbHxUser.class));
        verifyZeroInteractions(imService);
    }

    @Test
    public void nicknameRefreshUsesBusinessUserAndKeepsExistingWhenUnavailable() {
        TbHxUser existing = new TbHxUser().setId("row-id").setNickName("Old Alice");
        when(hxUserService.getHxUser("alice")).thenReturn(existing);
        when(userService.getById("alice")).thenReturn(new TbUser().setUserName("New Alice"), null,
                new TbUser());

        assertTrue(service.changeUserNickName("alice"));
        assertTrue(service.changeUserNickName("alice"));
        assertTrue(service.changeUserNickName("alice"));
        assertTrue(service.changeUserNickName("missing"));

        assertEquals("New Alice", existing.getNickName());
        verify(hxUserService).updateById(existing);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void diagnosticQueriesUseLocalTablesAndScopeListsToUser() {
        when(friendService.list(any())).thenReturn(Collections.emptyList());
        when(blackUserService.list(any())).thenReturn(Collections.emptyList());

        assertTrue(service.getUserInfo("alice"));
        service.getFriendPage("alice");
        service.getBlockUserPage("alice");

        verify(hxUserService).getHxUser("alice");
        ArgumentCaptor<Wrapper<TbFriend>> friends = ArgumentCaptor.forClass(Wrapper.class);
        verify(friendService).list(friends.capture());
        assertTrue(friends.getValue().getSqlSegment().contains("USER_ID"));
        assertTrue(friends.getValue().getSqlSegment().contains("STATUS"));
        assertTrue(((com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<TbFriend>) friends.getValue())
                .getParamNameValuePairs().containsValue("alice"));
        ArgumentCaptor<Wrapper<TbBlackUser>> blocked = ArgumentCaptor.forClass(Wrapper.class);
        verify(blackUserService).list(blocked.capture());
        assertTrue(blocked.getValue().getSqlSegment().contains("USER_ID"));
        assertTrue(((com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<TbBlackUser>) blocked.getValue())
                .getParamNameValuePairs().containsValue("alice"));
    }

    @Test
    public void diagnosticQueriesDoNotPropagateFailures() {
        when(hxUserService.getHxUser("alice")).thenThrow(new IllegalStateException("unavailable"));
        when(friendService.list(any())).thenThrow(new IllegalStateException("unavailable"));
        when(blackUserService.list(any())).thenThrow(new IllegalStateException("unavailable"));

        assertFalse(service.getUserInfo("alice"));
        service.getFriendPage("alice");
        service.getBlockUserPage("alice");
    }

    @Test
    public void blockIsIdempotentAndRemovesActiveFriendship() {
        TbBlackUser existing = new TbBlackUser().setId("block-id").setUserId("alice").setBlackUserId("bob");
        when(blackUserService.findByUserIdAndBlackUserId("alice", "bob")).thenReturn(null, existing);
        when(friendService.checkFriend("alice", "bob")).thenReturn(new TbFriend(), null);

        service.doBlack("alice", "bob");
        service.doBlack("alice", "bob");

        ArgumentCaptor<TbBlackUser> saved = ArgumentCaptor.forClass(TbBlackUser.class);
        verify(blackUserService).save(saved.capture());
        assertEquals("alice", saved.getValue().getUserId());
        assertEquals("bob", saved.getValue().getBlackUserId());
        assertNotNull(saved.getValue().getCreateDate());
        verify(friendService).moveFriend("alice", "bob");
    }

    @Test
    public void existingBlockStillRemovesActiveFriendship() {
        when(blackUserService.findByUserIdAndBlackUserId("alice", "bob")).thenReturn(new TbBlackUser());
        when(friendService.checkFriend("alice", "bob")).thenReturn(new TbFriend());

        service.doBlack("alice", "bob");

        verify(blackUserService, never()).save(any(TbBlackUser.class));
        verify(friendService).moveFriend("alice", "bob");
    }

    @Test
    public void unblockIsIdempotent() {
        TbBlackUser existing = new TbBlackUser().setId("block-id");
        when(blackUserService.findByUserIdAndBlackUserId("alice", "bob")).thenReturn(existing, null);

        service.removeBlockUser("alice", "bob");
        service.removeBlockUser("alice", "bob");

        verify(blackUserService).removeById("block-id");
        verifyZeroInteractions(friendService);
    }
}
