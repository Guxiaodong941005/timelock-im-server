package com.pb.main.api.service;

import com.pb.main.data.entity.TbUser;

/**
 * 环信服务
 * @author SunMing
 * @version 2021-11-20
 */
public interface HXService {

    /**
     * 用户注册
     * @param user
     */
    boolean userRegister(TbUser user);

    /**
     * 添加好友
     * @param hxUserId
     * @param hxFriendId
     * @return
     */
    boolean addFriend(String hxUserId, String hxFriendId);

    /**
     * 移除好友
     * @param hxUserId
     * @param hxFriendId
     * @return
     */
    boolean moveFriend(String hxUserId, String hxFriendId);

    /**
     * 发送消息
     * @param from
     * @param target
     * @param msg
     * @return
     */
    boolean sendMsg(String from, String target, String msg);

    /**
     * 发送消息
     * @param target
     * @param msg
     * @return
     */
    boolean sendSysMsg(String target, String msg);


    /**
     * 修改环信密码
     * @param hxUserId
     * @return
     */
    boolean changeUserPassword(String hxUserId);

    /**
     * 修改环信昵称
     * @param hxUserId
     * @return
     */
    boolean changeUserNickName(String hxUserId);

    /**
     * 获取用户属性
     * @param hxUserId
     * @return
     */
    boolean getUserInfo(String hxUserId);

    void getFriendPage(String hxUserId);

    /**
     * 拉黑用户
     * @param hxUserId
     * @param targetHxUserId
     */
    void doBlack(String hxUserId, String targetHxUserId);

    /**
     * 获取用户黑名单列表
     * @param hxUserId
     */
    void getBlockUserPage(String hxUserId);

    /**
     * 移除黑名单用户
     * @param hxUserId
     * @param targetHxUserId
     */
    void removeBlockUser(String hxUserId, String targetHxUserId);
}
