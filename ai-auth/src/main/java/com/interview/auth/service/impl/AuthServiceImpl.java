package com.interview.auth.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.interview.auth.dto.*;
import com.interview.auth.entity.User;
import com.interview.auth.mapper.UserMapper;
import com.interview.auth.service.AuthService;
import com.interview.auth.service.AvatarStorageService;
import com.interview.auth.service.RbacService;
import com.interview.auth.service.RegistrationCodeService;
import com.interview.common.constant.ErrorCode;
import com.interview.common.constant.UserStatus;
import com.interview.common.exception.BusinessException;
import com.interview.common.utils.JwtUtil;
import com.interview.common.utils.RedisUtil;
import com.interview.common.utils.AvatarPaths;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;

/**
 * 认证服务实现类
 * <p>
 * 提供用户注册、登录、退出、个人信息管理等认证相关功能。
 * 使用 Redis 进行验证码缓存和 Token 黑名单管理。
 * </p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserMapper userMapper;
    private final RedisUtil redisUtil;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final RbacService rbacService;
    private final AvatarStorageService avatarStorageService;
    private final RegistrationCodeService registrationCodeService;

    /**
     * Redis Key 前缀：Token 黑名单
     * 格式：token:blacklist:{jti}
     * 过期时间：Token 剩余有效期
     */
    private static final String TOKEN_BLACKLIST_PREFIX = "token:blacklist:";

    /**
     * Redis Key 前缀：登录失败次数
     * 格式：auth:login_fail:{account}
     * 过期时间：15 分钟
     */
    private static final String LOGIN_FAIL_PREFIX = "auth:login_fail:";

    /**
     * 登录失败次数上限
     */
    private static final int LOGIN_FAIL_LIMIT = 5;

    /**
     * 登录失败锁定时间（分钟）
     */
    private static final long LOGIN_FAIL_LOCK_MINUTES = 15;

    /**
     * 发送邮箱验证码
     * <p>
     * 生成 6 位数字验证码，缓存到 Redis（5分钟有效期）。
     * 同一邮箱 60 秒内只能发送一次（限流）。
     * </p>
     *
     * @param email 邮箱地址
     */
    @Override
    public void sendVerifyCode(String email) {
        registrationCodeService.send(email);
    }

    /**
     * 用户注册
     * <p>
     * 验证邮箱验证码，检查用户名和邮箱唯一性，
     * 创建新用户。
     * </p>
     *
     * @param request 注册请求（邮箱、用户名、密码、验证码）
     */
    @Override
    @Transactional(timeout = 15)
    public void register(RegisterRequest request) {
        // 1. 原子校验并占用验证码，未证明邮箱控制权前不暴露用户表中的查重结果。
        RegistrationCodeService.Ticket ticket = registrationCodeService.begin(request.getEmail(), request.getCode());
        AtomicBoolean preserve = new AtomicBoolean(false);
        boolean synchronizedTransaction = TransactionSynchronizationManager.isSynchronizationActive();
        if (synchronizedTransaction) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    // 数据库事务完成后才释放或消费；用户名冲突不延长验证码期限。
                    registrationCodeService.finish(ticket, status != STATUS_COMMITTED && preserve.get());
                }
            });
        }
        try {
            // 2. 使用规范化邮箱查重，用户名冲突允许修改用户名后使用原码再次提交。
            if (userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getEmail, ticket.email())) > 0) {
                throw new BusinessException(ErrorCode.EMAIL_EXISTS.getCode(), ErrorCode.EMAIL_EXISTS.getMessage());
            }
            if (userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getUsername, request.getUsername())) > 0) {
                preserve.set(true);
                throw new BusinessException(ErrorCode.USERNAME_EXISTS.getCode(), ErrorCode.USERNAME_EXISTS.getMessage());
            }
            // 3. 账号与默认角色仍在同一事务中创建，失败不会留下无角色账号。
            User user = new User();
            user.setEmail(ticket.email());
            user.setUsername(request.getUsername());
            user.setPassword(passwordEncoder.encode(request.getPassword()));
            user.setNickname(request.getUsername());
            user.setStatus(UserStatus.ACTIVE.getCode());
            user.setLoginCount(0);
            user.setLastLoginAt(LocalDateTime.now());
            userMapper.insert(user);
            rbacService.assignDefaultRole(user.getId());
            log.info("用户注册成功: userId={}", user.getId());
        } catch (DuplicateKeyException e) {
            // 4. 并发唯一键冲突按具体约束分类，不能把任意数据库错误当作用户名重复。
            ErrorCode conflict = duplicateConstraint(e);
            if (conflict != null) {
                preserve.set(conflict == ErrorCode.USERNAME_EXISTS);
                throw new BusinessException(conflict.getCode(), conflict.getMessage());
            }
            throw registrationFailure();
        } catch (BusinessException e) {
            if (e.getCode() == ErrorCode.EMAIL_EXISTS.getCode() || e.getCode() == ErrorCode.USERNAME_EXISTS.getCode()) throw e;
            throw registrationFailure();
        } catch (RuntimeException e) {
            throw registrationFailure();
        } finally {
            if (!synchronizedTransaction) registrationCodeService.finish(ticket, preserve.get());
        }
    }

    private ErrorCode duplicateConstraint(DuplicateKeyException exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql && sql.getErrorCode() == 1062) {
                String message = sql.getMessage() == null ? "" : sql.getMessage();
                if (message.matches("(?is).*for key ['`\"](?:[^'`\"]*\\.)?uk_username['`\"].*")) return ErrorCode.USERNAME_EXISTS;
                if (message.matches("(?is).*for key ['`\"](?:[^'`\"]*\\.)?uk_email['`\"].*")) return ErrorCode.EMAIL_EXISTS;
            }
        }
        return null;
    }

    private BusinessException registrationFailure() {
        return new BusinessException(ErrorCode.REGISTRATION_UNAVAILABLE.getCode(), ErrorCode.REGISTRATION_UNAVAILABLE.getMessage());
    }

    /**
     * 用户登录
     * <p>
     * 支持邮箱或用户名登录，验证密码，
     * 检查账户状态，生成 JWT Token。
     * </p>
     *
     * @param request 登录请求（账号、密码）
     * @return 登录响应（包含 Token）
     */
    @Override
    public LoginResponse login(LoginRequest request) {
        String account = request.getAccount();
        String password = request.getPassword();

        // 检查登录失败次数（防止暴力破解）
        String failKey = LOGIN_FAIL_PREFIX + account;
        String failCountStr = redisUtil.get(failKey);
        if (failCountStr != null) {
            int failCount = Integer.parseInt(failCountStr);
            if (failCount >= LOGIN_FAIL_LIMIT) {
                throw new BusinessException(ErrorCode.LOGIN_FAILED.getCode(),
                        ErrorCode.LOGIN_FAILED.getMessage());
            }
        }

        // 1. 根据账号（邮箱或用户名）查找用户
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<>();
        wrapper.and(w -> w.eq(User::getEmail, account).or().eq(User::getUsername, account));
        User user = userMapper.selectOne(wrapper);

        if (user == null) {
            incrementLoginFailCount(account);
            throw new BusinessException(ErrorCode.PASSWORD_ERROR.getCode(),
                    ErrorCode.PASSWORD_ERROR.getMessage());
        }

        // 2. 验证密码
        if (!passwordEncoder.matches(password, user.getPassword())) {
            incrementLoginFailCount(account);
            throw new BusinessException(ErrorCode.PASSWORD_ERROR.getCode(),
                    ErrorCode.PASSWORD_ERROR.getMessage());
        }

        // 3. 检查账户状态
        if (user.getStatus() != null && user.getStatus() == UserStatus.DISABLED.getCode()) {
            throw new BusinessException(ErrorCode.USER_DISABLED.getCode(),
                    ErrorCode.USER_DISABLED.getMessage());
        }

        // 4. 清除登录失败记录
        redisUtil.delete(failKey);

        // 5. 更新登录信息
        user.setLastLoginAt(LocalDateTime.now());
        user.setLoginCount((user.getLoginCount() != null ? user.getLoginCount() : 0) + 1);
//      user.setLoginCount(user.getLoginCount() + 1);
        userMapper.updateById(user);

        log.info("用户登录成功: {}", user.getUsername());

        // 6. 生成登录响应
        return generateLoginResponse(user);
    }

    /**
     * 退出登录
     * <p>
     * 将当前 Token 的 JTI 加入 Redis 黑名单，
     * 使 Token 在剩余有效期内失效。
     * </p>
     *
     * @param token JWT Token（从请求头获取）
     */
    @Override
    public void logout(String token) {
        invalidateToken(token);
    }

    /**
     * 获取当前用户信息
     *
     * @param userId 用户 ID（从 JWT Token 中解析）
     * @return 用户资料响应
     */
    @Override
    public UserProfileResponse getProfile(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND.getCode(),
                    ErrorCode.NOT_FOUND.getMessage());
        }

        // 当前用户接口统一返回实时角色和权限，前端据此恢复刷新后的权限状态。
        return UserProfileResponse.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .nickname(user.getNickname())
                .avatar(AvatarPaths.visibleUrl(user.getAvatar()))
                .roles(rbacService.getRoleCodes(userId))
                .permissions(rbacService.getPermissionCodes(userId))
                .build();
    }

    /**
     * 修改密码
     * <p>
     * 验证旧密码后更新为新密码，并将当前 Token 加入黑名单以确保安全。
     * </p>
     *
     * @param userId  用户 ID
     * @param request 修改密码请求（旧密码、新密码）
     * @param token   当前有效的 JWT Token（用于失效处理）
     */
    @Override
    public void changePassword(Long userId, ChangePasswordRequest request, String token) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND.getCode(),
                    ErrorCode.NOT_FOUND.getMessage());
        }

        // 验证旧密码
        if (!passwordEncoder.matches(request.getOldPassword(), user.getPassword())) {
            throw new BusinessException(ErrorCode.PASSWORD_ERROR.getCode(),
                    ErrorCode.PASSWORD_ERROR.getMessage());
        }

        // 检查新密码不能与旧密码相同
        if (passwordEncoder.matches(request.getNewPassword(), user.getPassword())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST.getCode(),
                    "新密码不能与旧密码相同");
        }

        // 更新为新密码
        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        userMapper.updateById(user);

        // 将当前 Token 加入黑名单，防止修改密码后旧 Token 仍有效
        invalidateToken(token);

        log.info("用户修改密码成功，旧 Token 已失效: {}", user.getUsername());
    }

    /**
     * 更新用户信息
     * <p>
     * 仅更新昵称；头像由专用上传接口维护。
     * </p>
     *
     * @param userId  用户 ID
     * @param request 更新请求（昵称）
     */
    @Override
    public void updateProfile(Long userId, UpdateProfileRequest request) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND.getCode(),
                    ErrorCode.NOT_FOUND.getMessage());
        }

        if (request.getNickname() != null) {
            user.setNickname(request.getNickname());
        }
        userMapper.updateById(user);
        log.info("用户信息更新成功: {}", user.getUsername());
    }

    /** 上传完成后才替换数据库地址；事务回滚时删除新文件，提交后删除旧文件。 */
    @Override
    @Transactional
    public void uploadAvatar(Long userId, MultipartFile file) {
        // 1. 锁定用户记录，串行处理同一账号的头像替换，避免旧文件清理相互干扰。
        User user = userMapper.selectByIdForUpdate(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND.getCode(), ErrorCode.NOT_FOUND.getMessage());
        }
        // 文件系统不能随数据库事务回滚，因此通过事务回调补偿新旧头像文件。
        // 2. 先校验并保存新图片，成功后再准备替换数据库中的相对地址。
        String previous = user.getAvatar();
        String next = avatarStorageService.store(file);
        boolean synchronizedTransaction = TransactionSynchronizationManager.isSynchronizationActive();
        // 3. 按事务结果清理文件：提交删除旧头像，回滚删除新头像，防止数据库引用失效文件。
        if (synchronizedTransaction) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) avatarStorageService.deleteStoredAvatar(previous);
                    else avatarStorageService.deleteStoredAvatar(next);
                }
            });
        }
        try {
            // 4. 更新用户头像地址；更新失败时清理本次新文件并保留旧头像。
            user.setAvatar(next);
            if (userMapper.updateById(user) != 1) {
                throw new BusinessException(ErrorCode.NOT_FOUND.getCode(), "用户不存在或头像更新失败");
            }
            if (!synchronizedTransaction) avatarStorageService.deleteStoredAvatar(previous);
        } catch (RuntimeException ex) {
            avatarStorageService.deleteStoredAvatar(next);
            throw ex;
        }
    }

    /**
     * 增加登录失败次数
     *
     * @param account 账号（邮箱或用户名）
     */
    private void incrementLoginFailCount(String account) {
        String failKey = LOGIN_FAIL_PREFIX + account;
        Long failCount = redisUtil.increment(failKey);
        if (failCount != null && failCount == 1) {
            // 首次失败，设置过期时间
            redisUtil.expire(failKey, LOGIN_FAIL_LOCK_MINUTES, TimeUnit.MINUTES);
        }
    }

    /**
     * 生成登录响应
     * <p>
     * 生成 JWT Token 并构建登录响应对象。
     * </p>
     *
     * @param user 用户实体
     * @return 登录响应（包含 Token 和用户信息）
     */
    private LoginResponse generateLoginResponse(User user) {
        // 生成 JWT Token
        String token = jwtUtil.generateToken(user.getId(), user.getUsername());

        // 构建响应
        LoginResponse.UserInfo userInfo = LoginResponse.UserInfo.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .nickname(user.getNickname())
                .avatar(AvatarPaths.visibleUrl(user.getAvatar()))
                .build();

        LoginResponse response = LoginResponse.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(604800L) // 7天（秒）
                .user(userInfo)
                .build();

        return response;
    }

    /**
     * 将指定 Token 加入 Redis 黑名单（使其立即失效）
     *
     * @param token JWT Token
     */
    private void invalidateToken(String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        try {
            // 1. 提取本次登录的唯一令牌编号，并计算它还剩多少有效时间。
            String jti = jwtUtil.extractJti(token);
            long expiration = jwtUtil.getExpiration(token);
            long remainingTime = expiration - System.currentTimeMillis();

            // 2. 黑名单只保存到令牌自然过期，既能立即注销，也避免永久累积无效记录。
            if (remainingTime > 0) {
                String blacklistKey = TOKEN_BLACKLIST_PREFIX + jti;
                redisUtil.set(blacklistKey, "1", remainingTime, TimeUnit.MILLISECONDS);
                log.info("Token 已加入黑名单: {}", jti);
            }
        } catch (Exception e) {
            log.warn("处理 Token 失败: {}", e.getMessage());
        }
    }
}
