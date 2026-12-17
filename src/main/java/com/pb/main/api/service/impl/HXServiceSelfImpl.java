package com.pb.main.api.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.pb.main.api.service.HXService;
import com.pb.main.constant.BaseConstant;
import com.pb.main.data.entity.TbBlackUser;
import com.pb.main.data.entity.TbFriend;
import com.pb.main.data.entity.TbHxUser;
import com.pb.main.data.entity.TbUser;
import com.pb.main.data.service.ITbBlackUserService;
import com.pb.main.data.service.ITbFriendService;
import com.pb.main.data.service.ITbHxUserService;
import com.pb.main.data.service.ITbUserService;
import com.pb.main.im.service.IMService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;

/**
 * 兼容 HXService 接口的自建 IM 适配器。
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "im.provider", havingValue = "self", matchIfMissing = true)
public class HXServiceSelfImpl implements HXService {

    private static final String COMPATIBILITY_PASSWORD = "CHANGE_ME_COMPAT_PASSWORD";

    @Autowired
    private ITbHxUserService hxUserService;

    @Autowired
    private ITbFriendService friendService;

    @Autowired
    private ITbBlackUserService blackUserService;

    @Autowired
    private ITbUserService userService;

    @Autowired
    private IMService imService;

    @Override
    public boolean userRegister(TbUser user) {
        try {
            TbHxUser hxUser = hxUserService.getHxUser(user.getId());
            boolean isNew = hxUser == null;
            if (isNew) {
                hxUser = new TbHxUser();
                hxUser.setCreateDate(new Date());
            }
            hxUser.setAccount(user.getId());
            hxUser.setPassword(COMPATIBILITY_PASSWORD);
            hxUser.setNickName(user.getUserName());
            hxUser.setHxUuid(user.getId());
            if (isNew) {
                hxUserService.save(hxUser);
            } else {
                hxUserService.updateById(hxUser);
            }
            return true;
        } catch (Exception e) {
            log.error("Self IM user registration failed", e);
            return false;
        }
    }

    @Override
    public boolean addFriend(String hxUserId, String hxFriendId) {
        try {
            friendService.addFriend(hxUserId, hxFriendId);
            return true;
        } catch (Exception e) {
            log.error("Self IM add friend failed: userId={}, friendId={}", hxUserId, hxFriendId, e);
            return false;
        }
    }

    @Override
    public boolean moveFriend(String hxUserId, String hxFriendId) {
        try {
            friendService.moveFriend(hxUserId, hxFriendId);
            return true;
        } catch (Exception e) {
            log.error("Self IM remove friend failed: userId={}, friendId={}", hxUserId, hxFriendId, e);
            return false;
        }
    }

    @Override
    public boolean sendMsg(String from, String target, String msg) {
        try {
            imService.sendPeerMessage(from, target, 1, msg, null, null, null, null, null);
            return true;
        } catch (Exception e) {
            log.error("Self IM send message failed: from={}, target={}", from, target, e);
            return false;
        }
    }

    @Override
    public boolean sendSysMsg(String target, String msg) {
        try {
            return imService.sendSysMsg(target, msg);
        } catch (Exception e) {
            log.error("Self IM send system message failed: target={}", target, e);
            return false;
        }
    }

    @Override
    public boolean changeUserPassword(String hxUserId) {
        log.info("Self IM uses JWT authentication; updating compatibility password only: userId={}", hxUserId);
        try {
            TbHxUser hxUser = hxUserService.getHxUser(hxUserId);
            if (hxUser != null) {
                hxUser.setPassword(COMPATIBILITY_PASSWORD);
                hxUserService.updateById(hxUser);
            }
            return true;
        } catch (Exception e) {
            log.error("Self IM update compatibility password failed: userId={}", hxUserId, e);
            return false;
        }
    }

    @Override
    public boolean changeUserNickName(String hxUserId) {
        try {
            TbHxUser hxUser = hxUserService.getHxUser(hxUserId);
            if (hxUser != null) {
                TbUser user = userService.getById(hxUserId);
                if (user != null && user.getUserName() != null) {
                    hxUser.setNickName(user.getUserName());
                    hxUserService.updateById(hxUser);
                }
            }
            return true;
        } catch (Exception e) {
            log.error("Self IM update nickname failed: userId={}", hxUserId, e);
            return false;
        }
    }

    @Override
    public boolean getUserInfo(String hxUserId) {
        try {
            TbHxUser hxUser = hxUserService.getHxUser(hxUserId);
            log.info("Self IM user info: userId={}, nickname={}", hxUserId,
                    hxUser == null ? null : hxUser.getNickName());
            return true;
        } catch (Exception e) {
            log.error("Self IM query user failed: userId={}", hxUserId, e);
            return false;
        }
    }

    @Override
    public void getFriendPage(String hxUserId) {
        try {
            QueryWrapper<TbFriend> query = new QueryWrapper<>();
            query.eq("USER_ID", hxUserId).eq("STATUS", BaseConstant.STRING_0);
            List<TbFriend> friends = friendService.list(query);
            log.info("Self IM friends: userId={}, count={}", hxUserId, friends.size());
        } catch (Exception e) {
            log.error("Self IM query friends failed: userId={}", hxUserId, e);
        }
    }

    @Override
    public void doBlack(String hxUserId, String targetHxUserId) {
        try {
            TbBlackUser blackUser = blackUserService.findByUserIdAndBlackUserId(hxUserId, targetHxUserId);
            if (blackUser == null) {
                blackUser = new TbBlackUser();
                blackUser.setUserId(hxUserId);
                blackUser.setBlackUserId(targetHxUserId);
                blackUser.setCreateDate(new Date());
                blackUserService.save(blackUser);
            }
            if (friendService.checkFriend(hxUserId, targetHxUserId) != null) {
                friendService.moveFriend(hxUserId, targetHxUserId);
            }
        } catch (Exception e) {
            log.error("Self IM block user failed: userId={}, target={}", hxUserId, targetHxUserId, e);
        }
    }

    @Override
    public void getBlockUserPage(String hxUserId) {
        try {
            QueryWrapper<TbBlackUser> query = new QueryWrapper<>();
            query.eq("USER_ID", hxUserId);
            List<TbBlackUser> blackUsers = blackUserService.list(query);
            log.info("Self IM blocked users: userId={}, count={}", hxUserId, blackUsers.size());
        } catch (Exception e) {
            log.error("Self IM query blocked users failed: userId={}", hxUserId, e);
        }
    }

    @Override
    public void removeBlockUser(String hxUserId, String targetHxUserId) {
        try {
            TbBlackUser blackUser = blackUserService.findByUserIdAndBlackUserId(hxUserId, targetHxUserId);
            if (blackUser != null) {
                blackUserService.removeById(blackUser.getId());
            }
        } catch (Exception e) {
            log.error("Self IM unblock user failed: userId={}, target={}", hxUserId, targetHxUserId, e);
        }
    }
}
