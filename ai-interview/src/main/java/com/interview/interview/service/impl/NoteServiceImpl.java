package com.interview.interview.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.interview.common.constant.NoteType;
import com.interview.interview.entity.InterviewNote;
import com.interview.interview.mapper.InterviewNoteMapper;
import com.interview.interview.service.InterviewResourceAccessService;
import com.interview.interview.service.NoteService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 笔记服务实现类
 * <p>
 * 提供面试笔记和问题笔记的读写功能。采用 "查询-判断-新建/更新" 模式：
 * 如果笔记已存在则更新，否则新建。
 * </p>
 * <p>
 * 笔记类型通过 {@link NoteType} 枚举区分：
 * <ul>
 *   <li>INTERVIEW - 面试整体笔记</li>
 *   <li>QUESTION - 具体问题笔记</li>
 * </ul>
 * </p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NoteServiceImpl implements NoteService {

    private static final long INTERVIEW_NOTE_QUESTION_SCOPE = 0L;

    private final InterviewNoteMapper noteMapper;
    private final InterviewResourceAccessService resourceAccessService;

    /**
     * {@inheritDoc}
     * <p>
     * 查询条件：面试 ID + 用户 ID + 笔记类型 = INTERVIEW
     * </p>
     */
    @Override
    public String getInterviewNote(Long interviewId, Long userId) {
        resourceAccessService.requireOwnedInterview(interviewId, userId);
        LambdaQueryWrapper<InterviewNote> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(InterviewNote::getInterviewId, interviewId);
        wrapper.eq(InterviewNote::getUserId, userId);
        wrapper.eq(InterviewNote::getNoteType, NoteType.INTERVIEW.getCode());
        wrapper.eq(InterviewNote::getQuestionId, INTERVIEW_NOTE_QUESTION_SCOPE);

        InterviewNote note = noteMapper.selectOne(wrapper);
        return note != null ? note.getNoteContent() : "";
    }

    /**
     * {@inheritDoc}
     * <p>
     * 实现逻辑：先查询是否存在，存在则更新，否则新建。
     * </p>
     */
    @Override
    public void saveInterviewNote(Long interviewId, Long userId, String content) {
        // 1. 先校验面试所有权；整场笔记用固定 questionId=0 与逐题笔记区分。
        resourceAccessService.requireOwnedInterview(interviewId, userId);
        LambdaQueryWrapper<InterviewNote> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(InterviewNote::getInterviewId, interviewId);
        wrapper.eq(InterviewNote::getUserId, userId);
        wrapper.eq(InterviewNote::getNoteType, NoteType.INTERVIEW.getCode());
        wrapper.eq(InterviewNote::getQuestionId, INTERVIEW_NOTE_QUESTION_SCOPE);

        // 2. 按面试、用户、类型和问题作用域查找，已有总笔记更新正文，否则创建新记录。
        InterviewNote note = noteMapper.selectOne(wrapper);

        if (note == null) {
            note = new InterviewNote();
            note.setInterviewId(interviewId);
            note.setUserId(userId);
            note.setNoteType(NoteType.INTERVIEW.getCode());
            note.setQuestionId(INTERVIEW_NOTE_QUESTION_SCOPE);
            note.setNoteContent(content);
            noteMapper.insert(note);
        } else {
            note.setNoteContent(content);
            noteMapper.updateById(note);
        }

        log.info("保存面试笔记: interviewId={}, userId={}", interviewId, userId);
    }

    /**
     * {@inheritDoc}
     * <p>
     * 查询条件：面试 ID + 问题 ID + 用户 ID + 笔记类型 = QUESTION
     * </p>
     */
    @Override
    public String getQuestionNote(Long interviewId, Long questionId, Long userId) {
        resourceAccessService.requireOwnedQuestion(interviewId, questionId, userId);
        LambdaQueryWrapper<InterviewNote> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(InterviewNote::getInterviewId, interviewId);
        wrapper.eq(InterviewNote::getQuestionId, questionId);
        wrapper.eq(InterviewNote::getUserId, userId);
        wrapper.eq(InterviewNote::getNoteType, NoteType.QUESTION.getCode());

        InterviewNote note = noteMapper.selectOne(wrapper);
        return note != null ? note.getNoteContent() : "";
    }

    /**
     * {@inheritDoc}
     * <p>
     * 实现逻辑：先查询是否存在，存在则更新，否则新建。
     * </p>
     */
    @Override
    public void saveQuestionNote(Long interviewId, Long questionId, Long userId, String content) {
        // 1. 同时校验面试归属和问题所属面试，防止跨用户或跨面试挂接私人笔记。
        resourceAccessService.requireOwnedQuestion(interviewId, questionId, userId);
        LambdaQueryWrapper<InterviewNote> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(InterviewNote::getInterviewId, interviewId);
        wrapper.eq(InterviewNote::getQuestionId, questionId);
        wrapper.eq(InterviewNote::getUserId, userId);
        wrapper.eq(InterviewNote::getNoteType, NoteType.QUESTION.getCode());

        // 2. 每题独立保存一条笔记，查询包含 questionId，避免同场不同题目互相覆盖。
        InterviewNote note = noteMapper.selectOne(wrapper);

        if (note == null) {
            note = new InterviewNote();
            note.setInterviewId(interviewId);
            note.setQuestionId(questionId);
            note.setUserId(userId);
            note.setNoteType(NoteType.QUESTION.getCode());
            note.setNoteContent(content);
            noteMapper.insert(note);
        } else {
            note.setNoteContent(content);
            noteMapper.updateById(note);
        }

        log.info("保存问题笔记: interviewId={}, questionId={}, userId={}", interviewId, questionId, userId);
    }
}
