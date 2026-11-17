/**
 * 精选音色库 —— Edge 神经网络语音（中文优先）
 *
 * 说明：中文音色经实测不支持 mstts:express-as 情感标签，
 * 氛围一律通过 prosody 声学参数（语速 / 音调 / 音量）+ 分句节奏实现。
 * 官方 VoiceTag 人设（VoicePersonalities）附在 official 字段，作为音色特征依据。
 */
(function (root) {
  'use strict';

  // 氛围配方：prosody 参数组合（rate/pitch/volume 为相对值）
  // gapMs  = 段与段之间额外留白（毫秒），用于制造呼吸/停顿感
  // maxLen = 该氛围下每句的最大字数，越小停顿越密
  const MOODS = {
    natural:   { label: '自然',   rate: '+0%',  pitch: '+0Hz',  volume: '+0%',
                 gapMs: 0,   maxLen: 160, desc: '原声呈现，最忠实于原文' },
    intimate:  { label: '耳边低语', rate: '-12%', pitch: '-6Hz',  volume: '-8%',
                 gapMs: 220, maxLen: 110, desc: '放慢节奏、压低声调，像在近处轻声说话' },
    asmr:      { label: '贴耳低语', rate: '-28%', pitch: '-12Hz', volume: '-20%',
                 gapMs: 900, maxLen: 60,  desc: '极慢极轻、贴近耳边，句间留白更长，适合放松与助眠' },
    magnetic:  { label: '低沉磁性', rate: '-10%', pitch: '-14Hz', volume: '+0%',
                 gapMs: 0,   maxLen: 160, desc: '沉稳浑厚、字句分明' },
    tender:    { label: '温柔舒缓', rate: '-8%',  pitch: '-2Hz',  volume: '-3%',
                 gapMs: 0,   maxLen: 160, desc: '温润舒缓，情绪饱满而不张扬' },
    playful:   { label: '灵动轻快', rate: '+6%',  pitch: '+8Hz',  volume: '+2%',
                 gapMs: 0,   maxLen: 160, desc: '轻快上扬，节奏明快' },
    storytelling: { label: '说书氛围', rate: '-6%', pitch: '-4Hz', volume: '+0%',
                 gapMs: 120, maxLen: 160, desc: '略慢的叙事节奏，适合小说与故事' }
  };

  // 男声（按声线风格区分）
  const MALE = [
    { id: 'yunjian',   name: '云健',   short: 'zh-CN-YunjianNeural',
      persona: '成熟磁性 · 浑厚男声', hook: '低沉有力，声线厚实有质感',
      official: 'Passion', mood: 'magnetic', audience: 'all', tag: ['成熟','磁性'] },
    { id: 'yunxi',     name: '云希',   short: 'zh-CN-YunxiNeural',
      persona: '清朗少年 · 明亮男声', hook: '清朗干净，少年感十足',
      official: 'Lively,Sunshine', mood: 'tender', audience: 'all', tag: ['清朗','少年'] },
    { id: 'yunyang',   name: '云扬',   short: 'zh-CN-YunyangNeural',
      persona: '沉稳播音 · 专业男声', hook: '字正腔圆，播音级清晰度',
      official: 'Professional,Reliable', mood: 'magnetic', audience: 'all', tag: ['专业','沉稳'] },
    { id: 'yunxia',    name: '云夏',   short: 'zh-CN-YunxiaNeural',
      persona: '清亮少年 · 轻快男声', hook: '干净清透，明亮轻盈',
      official: 'Cute', mood: 'tender', audience: 'all', tag: ['清亮','轻快'] }
  ];

  // 女声（按声线风格区分）
  const FEMALE = [
    { id: 'xiaoxiao',  name: '晓晓',   short: 'zh-CN-XiaoxiaoNeural',
      persona: '温柔知性 · 暖声', hook: '温暖柔和，听感自然亲切',
      official: 'Warm', mood: 'intimate', audience: 'all', tag: ['温柔','知性'] },
    { id: 'xiaoyi',    name: '晓伊',   short: 'zh-CN-XiaoyiNeural',
      persona: '灵动轻巧 · 少女感', hook: '轻巧有灵气，节奏活泼',
      official: 'Lively', mood: 'playful', audience: 'all', tag: ['灵动','轻巧'] },
    { id: 'xiaobei',   name: '晓北',   short: 'zh-CN-liaoning-XiaobeiNeural',
      persona: '东北口音 · 爽朗', hook: '东北口音的爽朗明亮，别样亲切',
      official: 'Humorous', mood: 'storytelling', audience: 'all', tag: ['东北','爽朗'] },
    { id: 'xiaoni',    name: '晓妮',   short: 'zh-CN-shaanxi-XiaoniNeural',
      persona: '西北口音 · 清脆', hook: '陕西官话的明亮清脆，独具风味',
      official: 'Bright', mood: 'natural', audience: 'all', tag: ['西北','清脆'] }
  ];

  const ALL = MALE.concat(FEMALE);
  function byId(id) { return ALL.find(v => v.id === id) || ALL[0]; }
  function byShort(short) { return ALL.find(v => v.short === short) || null; }

  const api = { MOODS, MALE, FEMALE, ALL, byId, byShort };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  root.TTSVoices = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
