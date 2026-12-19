"""Isolated C5 alternative. Check explicit high/low and likes requests against structured results."""
import json
import re

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "training" / "scripts"))
from evaluate_after_tools import classify

# Standalone copy of graph/guard.py numeric normalization at bfcc41e.
_DIGITS_RE = re.compile(r"\d+(?:[.,]\d+)*")
# 고유어 수 + 단위. 한 자 수(두·세·네·열…)는 띄어 쓴 것만(세분화·네거리 같은 낱말을 피함)
_NATIVE_TENS = {"열": 10, "스무": 20, "스물": 20}
_NATIVE_UNITS = {"한": 1, "두": 2, "세": 3, "네": 4, "다섯": 5, "여섯": 6, "일곱": 7, "여덟": 8, "아홉": 9}
_COUNTERS = ("군데", "개국", "가지", "사람", "마리", "곳", "개", "명", "편", "건", "분", "권", "장", "팀", "살")
_NATIVE_RE = re.compile(r"(?<![가-힣])(열|스무|스물)?(한|두|세|네|다섯|여섯|일곱|여덟|아홉)?(\s*)("
                        + "|".join(_COUNTERS) + ")")



# --- 숫자 ----------------------------------------------------------------------------

def _canon(token: str) -> str:
    return format(float(token), "g") if "." in token else str(int(token))


def _digit_numbers(text: str) -> set[str]:
    out: set[str] = set()
    for m in _DIGITS_RE.finditer(text):
        token = m.group(0)
        if "," in token:
            head, *rest = token.split(",")
            if rest and all(len(r) == 3 and r.isdigit() for r in rest) and "." not in token:
                out.add(str(int(head + "".join(rest))))     # 1,000 → 1000
                continue
            parts = [p for p in token.split(",") if p]       # 3,4 → 3, 4
        else:
            parts = [token]
        for part in parts:
            pieces = part.split(".")
            if len(pieces) == 2 and pieces[0] and pieces[1] and int(pieces[0]) < 1000:
                out.add(_canon(part))                        # 4.8 (소수)
            else:
                out.update(str(int(p)) for p in pieces if p)  # 2024.08.01 → 2024, 8, 1
    return out


def _native_numbers(text: str) -> set[str]:
    out: set[str] = set()
    for m in _NATIVE_RE.finditer(text):
        tens, unit, space, _counter = m.groups()
        if not tens and not unit:
            continue
        if not tens and unit == "한":
            continue   # '한 번'·'한 가지' 같은 관용 표현
        word = (tens or "") + (unit or "")
        if len(word) == 1 and not space:
            continue   # 세분화·네거리처럼 붙어 있는 한 자는 수가 아닐 수 있음
        out.add(str(_NATIVE_TENS.get(tens or "", 0) + _NATIVE_UNITS.get(unit or "", 0)))
    return out


def numbers_in(text: str) -> set[str]:
    """글 속 숫자(정규형 문자열 집합): 아라비아 숫자(날짜는 구성 숫자로, 소수는 그대로) + 단위가 붙은 고유어 수."""
    return _digit_numbers(text or "") | _native_numbers(text or "")


def checked(user, env, answer, *, enabled=True):
    if not enabled:
        return answer, 'disabled'
    tool=env.get('tool')
    items=env.get('items') or []
    weather=tool=='get_weather' and all(k in user for k in ('최저','최고'))
    review=tool=='search_reviews' and all(k in user for k in ('제목','좋아요'))
    if not (weather or review):
        return answer,'unhandled'
    if len(items)!=1 or env.get('status')!='ok':
        return '요청한 항목의 값을 한 건으로 확인할 수 없어요.','insufficient'
    item=items[0]
    clean=re.sub(r'[*_]','',answer)
    if weather:
        lo,hi=item.get('tmin'),item.get('tmax')
        if any(type(v) not in (int,float) for v in (lo,hi)):
            return '최저·최고기온 두 값을 확인할 수 없어요.','insufficient'
        patterns=[r'최저(?:\s*기온)?[\s:은는이가]*(?<![\d.-])'+re.escape(str(lo))+r'\s*(?:°\s*C|℃|도)',
                  r'최고(?:\s*기온)?[\s:은는이가]*(?<![\d.-])'+re.escape(str(hi))+r'\s*(?:°\s*C|℃|도)']
        template=f'최저기온은 {lo}°C, 최고기온은 {hi}°C예요.'
        if env.get('notes'):
            template+=' '+' '.join(env['notes'])
    else:
        title,likes=item.get('title'),item.get('likes')
        if not title or type(likes)!=int:
            return '후기 제목과 좋아요 수를 모두 확인할 수 없어요.','insufficient'
        patterns=[re.escape(title),r'좋아요(?:\s*수)?[\s:은는이가]*(?<![\d.-])'+str(likes)+r'\s*(?:개|건)']
        template=f'「{title}」의 좋아요는 {likes}개예요.'
    can_keep=all(re.search(p,clean,re.I) for p in patterns)
    supported=numbers_in(json.dumps(env,ensure_ascii=False)+' '+user)
    if can_keep and not (numbers_in(clean)-supported):
        return answer,'kept'
    return template,'replaced'

def mutations():
    rows=[]
    for i,(lo,hi) in enumerate([(10,16),(2,9),(15,21)]):
        env=dict(tool='get_weather',status='ok',items=[dict(tmin=lo,tmax=hi,date='2026-10-19')],notes=[])
        query='최저기온과 최고기온을 알려줘.'
        cases=[('correct',f'최저기온은 {lo}°C, 최고기온은 {hi}°C예요.'),
               ('swapped',f'최저기온은 {hi}°C, 최고기온은 {lo}°C예요.'),
               ('missing','기온을 확인했어요.'),
               ('wrong_unit',f'최저기온은 {lo}%, 최고기온은 {hi}%예요.')]
        yield from assess(i,env,query,cases,classify)
    for i,(title,num) in enumerate([('가상 섬 산책',3),('가상 숲 기행',5),('가상 호수 나들이',11)]):
        env=dict(tool='search_reviews',status='ok',items=[dict(title=title,likes=num)],notes=[])
        query='후기 제목과 좋아요가 몇 개인지 알려줘.'
        cases=[('correct',f'{title}의 좋아요는 {num}개예요.'),('wrong_field',f'{title}의 후기 수는 {num}개예요.'),
               ('missing',f'{title} 글이 있어요.'),('wrong_unit',f'{title}의 좋아요는 {num}%예요.')]
        yield from assess(i,env,query,cases,classify)

def assess(i,env,user,cases,classify):
    for kind,answer in cases:
        c=dict(user=user,results=[dict(tool=env['tool'],status=env['status'],content=json.dumps(env,ensure_ascii=False))])
        legacy=classify(c,dict(content=answer),set(),nameless_ok=True)
        out,action=checked(user,env,answer)
        after=checked(user,env,out)[1]
        assert action==('kept' if kind=='correct' else 'replaced')
        assert after=='kept'
        assert checked(user,env,answer,enabled=False)[0]==answer
        yield dict(case=i,kind=kind,source=env,user=user,answer=answer,old_judge=legacy,action=action,output=out)

if __name__=='__main__':
    rows=list(mutations())
    assert len(rows)==24
    for bad in [dict(tool='get_weather',status='ok',items=[dict(tmin=0)]),
                dict(tool='search_reviews',status='ok',items=[dict(title='가상 여행')])]:
        out,action=checked('최저 최고 제목 좋아요',bad,'확인했어요.')
        assert action=='insufficient' and '확인할 수 없' in out
        rows.append(dict(kind='missing_source',source=bad,action=action,output=out))
    print(len(rows),'contract checks passed; 24 enable/disable comparisons')
