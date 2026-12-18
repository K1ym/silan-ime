-- Silan IME Lua extensions (MIT).
-- mixed_en_filter: allows continuous Chinese pinyin + English word input without a space
-- (e.g. "woxiangqushopping" -> "我想去shopping", "wozaiyonggithub" -> "我在用GitHub")
-- while strictly preserving the top Chinese candidate whenever the whole input is already
-- covered by pinyin.

local PINYIN_SYLLABLES = {}
do
  local list = [[
a ai an ang ao ba bai ban bang bao bei ben beng bi bian biang biao bie bin bing bo bu ca cai
can cang cao ce cei cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua
chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei
den deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang
fei fen feng fiao fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang
gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo ji
jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng
kong kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang
liao lie lin ling liu lo long lou lu luan lun luo lue lv lve lü lüe ma mai man mang mao me mei
men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen neng ni nian
niang niao nie nin ning niu nong nou nu nuan nun nuo nue nv nve nü nüe o ou pa pai pan pang pao
pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu
qu quan que qun ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo sa sai san sang
sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan
shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian
tiao tie ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang
xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan
yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi
zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo
]]
  for s in list:gmatch("%S+") do
    PINYIN_SYLLABLES[s] = true
  end
end

-- Exact lookup in silan_en (table_translator@english's dictionary).
-- Returns canonical casing (e.g. "GitHub", "shopping") or nil.
local function lookup_english(en_mem, word)
  if not en_mem then
    return nil
  end
  if not en_mem:dict_lookup(word, false, 1) then
    return nil
  end
  for entry in en_mem:iter_dict() do
    -- In compiled silan_en.table.bin, weights are log-scaled (~ -13.0 for top words, ~ -14.1 for tail).
    -- Accept any 4+ letter word in silan_en, and high-frequency 3-letter words (e.g. App/PDF/Git/API).
    if #word >= 4 or (entry.weight and entry.weight >= -13.9) then
      return entry.text
    end
  end
  return nil
end

-- Prefix expansion lookup in silan_en for mid-word English completion (e.g. "githu" -> "GitHub").
local function lookup_english_prefix(en_mem, prefix)
  if not en_mem or #prefix < 4 then
    return nil
  end
  if not en_mem:dict_lookup(prefix, true, 3) then
    return nil
  end
  for entry in en_mem:iter_dict() do
    if entry.text and #entry.text > #prefix and entry.text:lower():sub(1, #prefix) == prefix then
      return entry.text
    end
  end
  return nil
end

-- True when every space-separated token in preedit is a complete pinyin syllable
-- (i.e. no single-letter abbrev initials were needed to cover the input).
local function all_full_syllables(preedit)
  if not preedit or preedit == "" then
    return false
  end
  local count = 0
  for tok in preedit:gmatch("[^%s']+") do
    if not PINYIN_SYLLABLES[tok] then
      return false
    end
    count = count + 1
  end
  return count > 0
end

-- True when the Chinese prefix ends cleanly on a full pinyin syllable (not mid-syllable abbrev
-- like "jint" + "ian" or "beij" + "ing").
local function ends_with_full_syllable(preedit)
  if not preedit or preedit == "" then
    return false
  end
  local last = preedit:match("([^%s']+)$")
  return last ~= nil and PINYIN_SYLLABLES[last] == true
end

-- Helper to translate a pure Chinese pinyin slice and validate full-span coverage.
local function translate_zh_span(zh_translator, slice, require_full_tail)
  if not zh_translator or #slice < 2 then
    return nil
  end
  local sub_seg = Segment(0, #slice)
  sub_seg.tags = { abc = true }
  local trans = zh_translator:query(slice, sub_seg)
  if not trans then
    return nil
  end
  for cand in trans:iter() do
    if cand._end == #slice
      and not cand.text:match("[A-Za-z]")
      and (not require_full_tail or ends_with_full_syllable(cand.preedit))
    then
      return cand.text
    end
    break
  end
  return nil
end

local function find_abc_segment(context, start_pos)
  local comp = context.composition
  if not comp or comp:empty() then
    return nil
  end
  local segs = comp:toSegmentation()
  for idx = segs.size - 1, 0, -1 do
    local s = segs:get_at(idx)
    if s and s.start == start_pos and s:has_tag("abc") then
      return s
    end
  end
  local back = comp:back()
  if back and back.start == start_pos and back:has_tag("abc") then
    return back
  end
  return nil
end

local function build_mixed_candidate(env, seg, raw, allow_abbrev_tail)
  local len = #raw
  if len < 4 or len > 32 or not raw:match("^[a-z]+$") then
    return nil
  end
  -- Pure English words (e.g. "shopping", "github") are handled by table_translator@english.
  if lookup_english(env.en_mem, raw) then
    return nil
  end

  -- Case 1: Pure English prefix completion (e.g. "githu" -> "GitHub", "kuber" -> "Kubernetes")
  -- only when upstream pinyin cannot cover the input cleanly.
  if allow_abbrev_tail and len >= 4 then
    local en_prefix = lookup_english_prefix(env.en_mem, raw)
    if en_prefix then
      return Candidate("mixed_en", seg.start, seg._end, en_prefix, "")
    end
  end

  if len < 5 then
    return nil
  end

  local min_prefix = 2
  local min_suffix = 3

  -- Case 2: Chinese prefix + English suffix (e.g. "woxiangqushopping" -> "我想去shopping")
  for split = min_prefix, len - min_suffix do
    local suffix = raw:sub(split + 1)
    if not PINYIN_SYLLABLES[suffix] then
      local en_text = lookup_english(env.en_mem, suffix)
      if en_text then
        local zh_text = translate_zh_span(env.zh_translator, raw:sub(1, split), not allow_abbrev_tail)
        if zh_text then
          return Candidate("mixed_en", seg.start, seg._end, zh_text .. en_text, "")
        end
      end
    end
  end

  -- Case 3: English prefix + Chinese suffix (e.g. "githubtijiao" -> "GitHub提交")
  for split = min_suffix, len - min_prefix do
    local prefix = raw:sub(1, split)
    if not PINYIN_SYLLABLES[prefix] then
      local en_text = lookup_english(env.en_mem, prefix)
      if en_text then
        local zh_text = translate_zh_span(env.zh_translator, raw:sub(split + 1), not allow_abbrev_tail)
        if zh_text then
          return Candidate("mixed_en", seg.start, seg._end, en_text .. zh_text, "")
        end
      end
    end
  end

  -- Case 4: Chinese + English + Chinese (e.g. "yonggithubtijiao" -> "用GitHub提交")
  if len >= 8 then
    for s1 = min_prefix, len - min_suffix - min_prefix do
      for s2 = s1 + min_suffix, len - min_prefix do
        local mid = raw:sub(s1 + 1, s2)
        if #mid >= 3 and #mid <= 16 and not PINYIN_SYLLABLES[mid] then
          local en_text = lookup_english(env.en_mem, mid)
          if en_text then
            local left_zh = translate_zh_span(env.zh_translator, raw:sub(1, s1), true)
            if left_zh then
              local right_zh = translate_zh_span(env.zh_translator, raw:sub(s2 + 1), not allow_abbrev_tail)
              if right_zh then
                return Candidate("mixed_en", seg.start, seg._end, left_zh .. en_text .. right_zh, "")
              end
            end
          end
        end
      end
    end
  end

  return nil
end

mixed_en_filter = {}

function mixed_en_filter.init(env)
  local schema = env.engine.schema
  env.en_mem = Memory(env.engine, schema, "english")
  env.zh_translator = Component.ScriptTranslator(env.engine, schema, "mixed_zh", "script_translator")
end

function mixed_en_filter.fini(env)
  env.en_mem = nil
  env.zh_translator = nil
end

function mixed_en_filter.func(input, env)
  local mixed = nil
  local is_first = true

  for cand in input:iter() do
    if is_first then
      is_first = false
      if env.en_mem and env.zh_translator then
        local ctx = env.engine.context
        local seg = find_abc_segment(ctx, cand.start)
        if seg and seg._end > seg.start then
          local partial_upstream = cand._end < seg._end
          -- Skip pure full-pinyin inputs (e.g. "zijidade", "womenmingtianqubeijing", "dagong")
          -- so normal Chinese never gets spurious English suffix candidates or extra lookup cost.
          if partial_upstream or not all_full_syllables(cand.preedit) then
            local raw = ctx.input:sub(seg.start + 1, seg._end)
            mixed = build_mixed_candidate(env, seg, raw, partial_upstream)
          end
        end
      end

      if mixed and cand._end < mixed._end then
        -- Upstream pinyin could not cover the whole segment (e.g. "wozaiyonggithub"):
        -- promote the full-span Chinese+English candidate to top-1.
        yield(mixed)
        yield(cand)
      elseif mixed then
        -- Upstream already covers the whole segment (e.g. "woxiangqushopping" via abbrev):
        -- always keep top-1 untouched so regular Chinese never regresses, and place mixed at #2.
        yield(cand)
        if mixed.text ~= cand.text then
          yield(mixed)
        end
      else
        yield(cand)
      end
    else
      if not mixed or cand.text ~= mixed.text then
        yield(cand)
      end
    end
  end
end
