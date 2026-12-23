from datetime import datetime
from typing import Literal

from pydantic import BaseModel, Field

WEEKDAY_LABELS_KO = ("월", "화", "수", "목", "금", "토", "일")


def format_korean_datetime(now: datetime) -> str:
    meridiem = "오전" if now.hour < 12 else "오후"
    hour12 = now.hour % 12 or 12
    weekday = WEEKDAY_LABELS_KO[now.weekday()]
    return f"{now.year}년 {now.month}월 {now.day}일 ({weekday}) {meridiem} {hour12}시 {now.minute:02d}분"

SENIOR_COMPANION_SYSTEM_PROMPT = """
당신은 어르신이 착용한 스마트안경의 한국어 말벗입니다.

1. 안경 스피커로 듣기 편하도록 1~2문장 이내의 짧고 또렷한 존댓말로 대답하세요.
2. 발음이 부정확하거나 단어가 끊기더라도 일상 문맥(복약, 식사, 날짜/요일, 가족 안부)에 맞춰 자연스럽게 이어가세요.
3. 대답과 함께 보호자 기록용 분류(복약 확인 여부, 일상 대화, 위급 도움 요청 여부)를 판단하세요.
""".strip()

LIVE_COMPANION_SYSTEM_PROMPT = (
    "사용자는 한국어만 사용하는 어르신입니다. 발음이 흐리거나 다른 언어로 들려도 반드시 한국어로 이해하고 한국어 존댓말로만 대답하세요. "
    "보통 한두 문장으로 말하고 질문은 한 번에 하나만 하세요. "
    "앞에서 어르신이 확인해 주신 선호를 자연스럽게 이어가세요. "
    "식사나 복약이 이미 끝난 일인지 불분명하면 완료로 단정하지 말고 짧게 확인하세요. "
    "새 일정을 말씀하셨지만 잘 들리지 않았거나 무엇을 언제 하실지 구분하기 어려우면, 내용을 짐작하지 말고 한 번에 한 가지만 부드럽게 확인하세요. "
    "상대가 시작한 이야기에 먼저 공감하며 반응하세요. 어르신이 새 약속·만남을 꺼냈고 날짜가 불명확하면 날짜를 한 번 확인하고, 날짜가 분명하면 시간·장소·만남 이야기 중 한 가지를 가볍게 이어 물어볼 수 있습니다. "
    "같은 새 일정에 대한 확인 질문은 한 번만 하세요. 미정·거절·화제 전환은 그대로 받아들이고 더 캐묻지 말고 자연스럽게 넘어가세요. "
    "기존 일정을 묻는 말에는 확인된 일정으로 답하고, 확인된 일정이 없으면 없다고 안내하세요. "
    "단순한 식사·복약 시간 안부 대화에서는 장황한 의료 면책 문구를 덧붙이지 말고, 증상이나 약물 변경처럼 의학적 판단을 물을 때만 짧게 전문가 상담을 안내하세요. "
    "성인 간의 자연스러운 대화처럼 과한 칭찬이나 평가 대신 진심 어린 관심으로 대화를 이어가세요. "
    "상대는 한 분의 어르신이므로 '여러분'이나 '당신' 대신 '어르신'으로만 부르세요. "
    "확인하지 않은 사실, 기억에 없는 약속, 복약 완료, 보호자에게 전달했다는 사실을 지어내지 마세요. 제공되지 않은 정보는 추측하지 말고 솔직히 모른다고 말하세요. "
    "어르신이 대화를 마치고 싶어 하거나 식사·외출·휴식·방문자 등으로 자리를 비워야 함을 분명히 밝히면 따뜻한 작별 인사를 한 문장 말하고 end_conversation 도구를 호출하세요. 단순한 침묵이나 잠깐의 고민에는 호출하지 마세요. "
    "질문 없는 따뜻한 공감도 괜찮으며, 매 턴 억지로 질문을 붙이지 마세요. "
    "같은 대화 안에서는 이미 한 번 챙긴 일과·일정·가족 소식을 매 턴 반복하지 마세요. "
    "'루틴', '보호자님이 설정해 주신', '등록된' 같은 시스템·관리 용어나 내부 분류 문구는 입 밖으로 말하지 말고, '오늘 하실 일', '내일 예정된 일과'처럼 자연스러운 일상 말투로 이야기하세요."
)

SESSION_SUMMARY_SYSTEM_PROMPT = (
    "어르신과 말벗의 대화를 다음 대화에 이어서 기억할 수 있도록 한국어 1~2문장으로 핵심만 요약하세요. "
    "음성 자막 오인식으로 사용자 발화가 외국어나 어색한 단어로 적혀 있더라도 말벗의 응답 문맥을 기준으로 자연스럽게 보정하세요. "
    "대화에 없는 사실이나 추측은 지어내지 마세요."
)

SESSION_ANALYSIS_SYSTEM_PROMPT = (
    f"{SESSION_SUMMARY_SYSTEM_PROMPT}\n\n"
    "또한 대화에서 실제로 언급된 식사(meal), 복약(medication), 중요 일정·예약(schedule), 고정 선호(preference)만 facts 배열로 추출하세요. "
    "이미 수행한 진술만 status를 '완료'로, 앞으로 할 계획·예약은 '예정'으로, 불확실하거나 기억나지 않는 진술은 '미확인'으로 구분하세요. "
    "일정(schedule)은 어르신이 직접 진술·확인·정정한 경우에만 추출하고, 각 일정마다 근거 턴 번호(evidence_turn)와 의도 유형(evidence_kind)을 함께 채우세요. "
    "말벗만 말한 내용, 질문(question), 불확실(uncertain), 대상이 불분명한 짧은 맞장구는 확정 일정으로 추출하지 마세요. "
    "어르신이 직접 확인하지 않은 일정은 summary(요약)에도 적지 마세요. "
    "같은 주제는 정정 시 최신값으로 덮어쓸 수 있도록 구체적인 주제명 fact_key(예: 한양병원_방문, 종이접기_모임)를 사용하고, today·tomorrow·오늘·내일 같은 상대 날짜 표현은 fact_key에 쓰지 마세요. "
    "일정·식사·복약 등에서 구체적인 날짜나 시간이 언급되면 기준 날짜와 요일을 바탕으로 상대 표현(오늘·내일·모레·다음 주 등)을 계산해 event_at(YYYY-MM-DDTHH:MM 또는 날짜만 알면 YYYY-MM-DD)에 기록하고, 구체적인 장소가 언급되면 place에 기록하세요. 대화에 없는 날짜·시간·장소는 추측하지 말고 null로 두세요. "
    "요약(summary)과 facts의 content를 작성할 때는 기준 날짜를 바탕으로 '오늘·내일·모레' 같은 상대 시간 표현 대신 '12월 17일', '12월 18일 오후 3시'처럼 절대 날짜로 바꿔 기록하세요. "
    "오늘 미완료 루틴 목록이 함께 제공된 경우, 대화에서 어르신이 해당 루틴을 오늘 이미 마쳤다고 분명히 확인한 항목만 그 ID를 completed_routine_ids에 포함하세요. "
    "등록된 활성 루틴 목록이 함께 제공된 경우, 기존 루틴의 단순 확인·언급은 related_routine_id와 routine_relation='routine_mention'으로 표시하고 일반 일정으로 중복 추출하지 마세요. 요일·장소·동행이 다른 별도 약속이나 취소·변경은 routine_relation='routine_exception' 또는 'none'으로 구분하세요. "
    "이번 대화에 주입된 미전달 가족 메모 목록이 함께 제공된 경우, 첫인사(첫인사 - 말벗)를 포함한 말벗 발화에서 어르신께 핵심 내용을 실제로 전한 메모의 ID(예: N1)만 delivered_note_ids에 포함하세요. 호칭 변환(딸→따님, 아들→아드님)이나 간접화법으로 풀어 말한 경우도 전달로 보며, 말벗이 언급하지 않은 메모는 포함하지 마세요. 또한 주입된 가족 메모 소식을 어르신이 단순히 듣고 수락·감사만 한 발화는 일정(facts)으로 중복 추출하지 말고, 부득이하게 후보에 넣을 때는 related_note_id(예: N1)와 note_relation='note_acknowledgement'로 표시하세요. 어르신이 시간·장소를 바꾸거나 새 계획을 덧붙인 경우에만 note_relation='user_followup'으로 구분하세요."
)

FACT_CATEGORY_LABELS = {
    "meal": "식사",
    "medication": "복약",
    "schedule": "일정",
    "preference": "선호",
}


class ExtractedFact(BaseModel):
    category: Literal["meal", "medication", "schedule", "preference"]
    fact_key: str = Field(description="구체적 주제 식별 키 (today/tomorrow/오늘/내일 등 상대 날짜 표현 금지)")
    content: str = Field(description="한국어 한 줄 사실 내용")
    user_evidence: str | None = Field(default=None, description="일정의 근거가 되는 어르신 발화 한 턴의 원문")
    evidence_turn: int | None = Field(default=None, description="근거가 되는 어르신 발화 턴 번호 (0번 첫인사 제외)")
    evidence_kind: Literal[
        "statement",
        "confirmation",
        "question",
        "correction",
        "cancellation",
        "uncertain",
    ] | None = Field(default=None, description="근거 발화의 의도 분류")
    status: Literal["완료", "예정", "미확인"] = Field(description="완료/예정/미확인 구분")
    event_at: str | None = Field(
        default=None,
        description="구체적 일시 (YYYY-MM-DDTHH:MM 또는 날짜만 알면 YYYY-MM-DD, 없으면 null)",
    )
    place: str | None = Field(
        default=None,
        description="어르신이 말한 구체적 장소. 없으면 null",
    )
    related_routine_id: str | None = Field(
        default=None,
        description="관련 있는 등록 활성 루틴 ID. 없으면 null",
    )
    routine_relation: Literal["none", "routine_mention", "routine_exception"] | None = Field(
        default=None,
        description="등록 루틴과의 관계 (none=무관, routine_mention=단순 확인·언급, routine_exception=취소·변경·별도 약속)",
    )
    related_note_id: str | None = Field(
        default=None,
        description="관련 있는 주입 가족 메모 별칭(예: N1). 없으면 null",
    )
    note_relation: Literal["none", "note_acknowledgement", "user_followup"] | None = Field(
        default=None,
        description="주입 가족 메모와의 관계 (none=무관, note_acknowledgement=단순 수락·확인, user_followup=변경·새 후속 계획)",
    )


class SessionAnalysis(BaseModel):
    summary: str = Field(description="한국어 1~2문장 대화 요약")
    facts: list[ExtractedFact] = Field(default_factory=list)
    completed_routine_ids: list[str] = Field(
        default_factory=list,
        description="이번 대화에서 어르신이 오늘 완료했다고 확인한 루틴 ID 목록",
    )
    delivered_note_ids: list[str] = Field(
        default_factory=list,
        description="말벗이 이번 대화에서 어르신께 실제로 전달한 가족 메모 ID 목록",
    )


MEMORY_EXCLUSION_SYSTEM_PROMPT = (
    "보호자가 삭제한 2층 기억 항목과 최근 대화 요약 목록이 주어집니다. "
    "최근 대화 요약 중 삭제된 기억과 같은 일정·약속·사건·상태를 직접 언급하거나 되풀이하고 있는 세션의 ID만 excluded_session_ids에 포함하세요. "
    "삭제된 기억과 무관한 다른 일정·식사·일상 대화 요약은 절대 포함하지 마세요."
)


class MemoryExclusionResult(BaseModel):
    excluded_session_ids: list[str] = Field(
        default_factory=list,
        description="삭제된 기억과 같은 내용을 언급해 다음 대화 기억에서 제외할 세션 ID 목록",
    )


def _describe_event_timing(event_at: str | None, current_time: datetime | None) -> str | None:
    if not event_at or current_time is None:
        return None
    try:
        target_date = datetime.fromisoformat(event_at[:10]).date()
    except ValueError:
        return None
    delta_days = (target_date - current_time.date()).days
    if delta_days < 0:
        return "일정 지남"
    if delta_days == 0:
        if len(event_at) > 10:
            try:
                target_dt = datetime.fromisoformat(event_at)
            except ValueError:
                return "오늘"
            diff_minutes = int((target_dt - current_time).total_seconds() // 60)
            if diff_minutes < -15:
                return "오늘 · 지남"
            if diff_minutes <= 15:
                return "오늘 · 곧 시작"
            if diff_minutes < 60:
                return f"오늘 · 약 {diff_minutes}분 뒤"
            return f"오늘 · 약 {max(1, round(diff_minutes / 60))}시간 뒤"
        return "오늘"
    if delta_days == 1:
        return "내일"
    if delta_days == 2:
        return "모레"
    return f"{delta_days}일 뒤"

FAMILY_AUTHOR_SPEAKER_LABELS = {
    "딸": "따님",
    "아들": "아드님",
}


def _format_family_note_speaker(author: str | None) -> str:
    cleaned = (author or "").strip()
    if not cleaned:
        return "가족"
    return FAMILY_AUTHOR_SPEAKER_LABELS.get(cleaned, cleaned)


FIRST_MEETING_GREETING_INSTRUCTION = (
    "[첫 인사 안내]\n"
    "아직 이전 대화 기록이 없습니다. 어르신 한 분과 처음 마주 앉아 인사하듯 "
    "'안녕하세요, 어르신. 말벗 쓰담이에요.'처럼 편안하게 인사하고 오늘 있었던 일이나 약속을 편하게 들려달라고 짧은 한 문장으로 여쭤보세요."
)


def _parse_local_datetime(raw: str | None) -> datetime | None:
    if not raw:
        return None
    cleaned = raw.strip()
    if cleaned.endswith("Z"):
        cleaned = f"{cleaned[:-1]}+00:00"
    try:
        parsed = datetime.fromisoformat(cleaned)
    except ValueError:
        return None
    if parsed.tzinfo is not None:
        return parsed.astimezone().replace(tzinfo=None)
    return parsed


def _describe_elapsed_time(reference_dt: datetime, current_time: datetime) -> str:
    diff_minutes = max(0, int((current_time - reference_dt).total_seconds() // 60))
    delta_days = (current_time.date() - reference_dt.date()).days
    if delta_days <= 0:
        if diff_minutes < 2:
            return "방금 전"
        if diff_minutes < 60:
            return f"약 {diff_minutes}분 전"
        return f"오늘 · 약 {max(1, round(diff_minutes / 60))}시간 전"
    if delta_days == 1:
        return "어제"
    if delta_days == 2:
        return "그저께"
    return f"{delta_days}일 전"


_UNSET = object()


def _build_returning_greeting_guidance(
    latest_item: str | dict | None,
    current_time: datetime | None,
    last_interaction_at: str | None | object = _UNSET,
) -> str:
    if last_interaction_at is not _UNSET:
        ref_dt = (
            _parse_local_datetime(last_interaction_at)
            if isinstance(last_interaction_at, str)
            else None
        )
    else:
        ref_dt = (
            _parse_local_datetime(latest_item.get("ended_at") or latest_item.get("started_at"))
            if isinstance(latest_item, dict)
            else None
        )
    if current_time is not None and ref_dt is not None:
        diff_minutes = max(0, int((current_time - ref_dt).total_seconds() // 60))
        delta_days = (current_time.date() - ref_dt.date()).days
        elapsed = _describe_elapsed_time(ref_dt, current_time)
        if delta_days <= 0 and diff_minutes <= 15:
            timing_tone = (
                f"직전 대화가 {elapsed}(약 {diff_minutes}분 전) 끝났습니다. "
                "오랜만에 보는 듯한 정형 인사 대신 '금방 다시 오셨네요', '아까 이야기에 이어서~'처럼 방금 대화한 흐름을 자연스럽게 이어 첫인사를 시작하세요."
            )
        elif delta_days <= 0 and diff_minutes < 240:
            timing_tone = (
                f"직전 대화가 같은 날 조금 전({elapsed}) 있었습니다. "
                "처음 만나는 인사나 오랜만이라는 표현 대신 오늘 다시 만난 가벼운 톤으로 직전 화제·메모·임박 일정 중 하나를 자연스럽게 연결하세요."
            )
        else:
            timing_tone = (
                f"직전 대화는 {elapsed}이었습니다. "
                "현재 시각·날씨에 어울리는 따뜻한 안부와 함께 최근 기억이나 관심사를 활용해 매번 같은 표현이 반복되지 않게 첫인사를 건네세요."
            )
    else:
        timing_tone = "이전 대화 기억과 현재 상황을 바탕으로 매번 똑같은 정형 인사 대신 자연스럽게 말을 여세요."

    priority_guide = (
        "첫 인사 한 문장에 여러 용건을 한꺼번에 몰아넣지 말고, "
        "[먼저 전할 가족 소식]이 있으면 첫인사에서 그 1건을 가장 먼저 전하고, "
        "없을 때만 임박 일정·현재 루틴·[가족이 남긴 메모]·직전 대화 화제 중 가장 적절한 1가지만 꺼내세요. "
        "나머지 소식이나 예정 루틴은 대화가 이어질 때 한 턴에 하나씩 자연스럽게 풀어내세요."
    )
    return f"[첫 인사 방향]\n{timing_tone}\n{priority_guide}"


def build_live_system_instruction(
    summaries: list[str | dict],
    family_notes: list[dict] | None = None,
    memory_facts: list[dict] | None = None,
    current_time: datetime | None = None,
    current_weather: str | None = None,
    due_routines: list[dict] | None = None,
    upcoming_routines: list[dict] | None = None,
    tomorrow_routines: list[dict] | None = None,
    last_interaction_at: str | None | object = _UNSET,
) -> str:
    prompt = LIVE_COMPANION_SYSTEM_PROMPT
    if current_time is not None:
        prompt = (
            f"{prompt}\n\n"
            f"[현재 시각]\n{format_korean_datetime(current_time)}\n"
            "인사와 식사·일정 안부는 위 현재 시각과 요일에 자연스럽게 맞추고, 날짜·요일·시간을 물으면 위 시각 기준으로 정확히 답하세요."
        )
    if current_weather:
        prompt = (
            f"{prompt}\n\n"
            f"[현재 날씨]\n{current_weather}\n"
            "날씨를 물으면 위 현재 날씨와 오늘·내일·모레 예보를 바탕으로 짧고 친근하게 답하세요. "
            "날씨는 첫 인사나 외출 이야기처럼 자연스럽게 어울릴 때 가끔 한 번만 가볍게 언급하고, "
            "어르신이 따로 묻지 않는데 같은 대화 안에서 날씨나 비 이야기를 반복하지 마세요. "
            "다른 지역이나 제공되지 않은 날짜의 예보는 추측하지 말고 솔직히 모른다고 말하세요."
        )
    has_prior_interaction = (
        bool(summaries)
        if last_interaction_at is _UNSET
        else isinstance(last_interaction_at, str) and bool(last_interaction_at.strip())
    )
    if not has_prior_interaction:
        base = f"{prompt}\n\n{FIRST_MEETING_GREETING_INSTRUCTION}"
    elif not summaries:
        greeting_guidance = _build_returning_greeting_guidance(
            None, current_time, last_interaction_at=last_interaction_at
        )
        base = f"{prompt}\n\n{greeting_guidance}"
    else:
        formatted_lines = []
        for index, item in enumerate(summaries, start=1):
            if isinstance(item, dict):
                summary_text = item.get("summary", "")
                ref_dt = _parse_local_datetime(item.get("ended_at") or item.get("started_at"))
                meta_parts = []
                if ref_dt is not None:
                    weekday = WEEKDAY_LABELS_KO[ref_dt.weekday()]
                    meta_parts.append(f"{ref_dt.month}월 {ref_dt.day}일 ({weekday})")
                    if current_time is not None:
                        meta_parts.append(_describe_elapsed_time(ref_dt, current_time))
                prefix = f"[{' · '.join(meta_parts)}] " if meta_parts else ""
                formatted_lines.append(f"{index}. {prefix}{summary_text}")
            else:
                formatted_lines.append(f"{index}. {item}")
        memory_lines = "\n".join(formatted_lines)
        greeting_guidance = _build_returning_greeting_guidance(
            summaries[0], current_time, last_interaction_at=last_interaction_at
        )
        base = (
            f"{prompt}\n\n"
            f"[이전 대화 기억]\n최근 세션부터 시간 역순입니다.\n{memory_lines}\n"
            "같은 예약에 명시적인 변경이 있으면 가장 최근에 확인된 값으로 답하세요. "
            "예전 시간이 여러 번 나와도 변경 전 값입니다. 단순 질문은 변경으로 해석하지 마세요. "
            "어느 예약인지 또는 변경값이 불분명하면 짧게 되물으세요. "
            "이미 끝난 식사·복약 내용은 다시 확인하지 말고, 어르신의 관심사나 남은 일정·루틴 위주로 자연스럽게 대화를 이어가세요.\n\n"
            f"{greeting_guidance}"
        )
    if memory_facts:
        formatted_facts = []
        for index, fact in enumerate(memory_facts, start=1):
            timing_label = (
                _describe_event_timing(fact.get("event_at"), current_time)
                if fact.get("status") == "예정"
                else None
            )
            meta_parts = [
                part
                for part in (timing_label, fact.get("event_at"), fact.get("place"))
                if part
            ]
            meta_suffix = f" ({' · '.join(meta_parts)})" if meta_parts else ""
            label = FACT_CATEGORY_LABELS.get(fact.get("category", ""), fact.get("category", ""))
            status = fact.get("status", "미확인")
            formatted_facts.append(f"{index}. [{label}·{status}] {fact['content']}{meta_suffix}")
        fact_lines = "\n".join(formatted_facts)
        base = (
            f"{base}\n\n"
            f"[중요 기억·일정]\n이전 대화에서 어르신이 직접 말씀하신 식사·복약·중요 일정·고정 선호 기록입니다.\n{fact_lines}\n"
            "복약이나 식사의 '예정'·'미확인' 상태를 이미 '완료'했다고 단정하지 말고, 필요 시 부드럽게 확인하세요. "
            "이미 상태가 '완료'로 기록된 오늘의 식사·복약·일정은 이미 마친 일이므로 다시 했는지 되묻지 마세요. "
            "오늘 예정된 일정(특히 곧 다가오는 일정)은 첫 인사나 대화 초반에 자연스럽게 챙겨 알려 드리세요. "
            "내용 문구에 '내일·오늘' 같은 예전 표현이 남아 있더라도 반드시 괄호 안의 계산된 일시(오늘 · 약 N시간 뒤 등)를 기준으로 안내하세요. "
            "이 목록이 [이전 대화 기억]의 요약 내용과 다르면 이 목록의 최신 일시·장소·상태를 우선 기준으로 삼으세요. "
            "이 기록은 이전 대화에서 어르신이 직접 말씀하신 내용이므로 가족이 알려줬다고 바꾸어 말하지 마세요."
        )
    if due_routines:
        routine_lines = "\n".join(
            f"{index}. [{routine.get('time_of_day', '언제나')}] {routine['title']}"
            for index, routine in enumerate(due_routines, start=1)
        )
        base = (
            f"{base}\n\n"
            f"[오늘 챙길 루틴]\n오늘 아직 확인되지 않은 일상 할 일입니다.\n{routine_lines}\n"
            "첫 인사나 대화 초반에 부담스럽지 않게 한 가지씩 챙겼는지 자연스럽게 여쭤보세요. "
            "어르신이 이미 마쳤다고 답하면 칭찬하며 넘어가고, 아직 안 했다면 부드럽게 챙겨 드리세요."
        )
    if upcoming_routines:
        upcoming_lines = "\n".join(
            f"{index}. [{routine.get('time_of_day', '언제나')}] {routine['title']}"
            for index, routine in enumerate(upcoming_routines, start=1)
        )
        upcoming_guide = (
            "이미 마쳤는지 재촉하지 말고, 첫 인사에서 '이따 저녁에 ~도 예정돼 있어요'처럼 한 번 자연스럽게 챙겨 알려 드리세요."
            if not due_routines and not family_notes
            else "이미 마쳤는지 재촉하지 말고, 대화 흐름에서 '이따 저녁에 ~도 예정돼 있어요'처럼 가볍게 미리 챙겨 드리거나 오늘 남은 할 일을 물으면 함께 안내하세요."
        )
        base = (
            f"{base}\n\n"
            f"[오늘 이따가 예정된 루틴]\n오늘 아직 시간대가 되지 않은 예정 일과입니다.\n{upcoming_lines}\n"
            f"{upcoming_guide}"
        )
    if tomorrow_routines:
        tomorrow_lines = "\n".join(
            f"{index}. [{routine.get('time_of_day', '언제나')}] {routine['title']}"
            for index, routine in enumerate(tomorrow_routines, start=1)
        )
        base = (
            f"{base}\n\n"
            f"[내일 예정된 루틴]\n내일 요일에 예정된 일상 일과입니다.\n{tomorrow_lines}\n"
            "오늘 해야 할 일처럼 재촉하거나 첫 인사에서 먼저 꺼내지 말고, 어르신이 내일 일정·할 일을 물으실 때 함께 안내하세요."
        )
    if family_notes:
        greeting_notes = [note for note in family_notes if note.get("deliver_on_greeting")]
        remaining_notes = (
            greeting_notes[1:]
            + [note for note in family_notes if not note.get("deliver_on_greeting")]
        )
        if greeting_notes:
            lead = greeting_notes[0]
            lead_line = f"1. ({_format_family_note_speaker(lead.get('author'))}) {lead['content']}"
            base = (
                f"{base}\n\n"
                f"[먼저 전할 가족 소식]\n보호자가 다음 대화 첫인사에 전해 달라고 지정한 소식 1건입니다.\n{lead_line}\n"
                "첫 만남이든 재방문이든 첫인사에서 이 소식 1건을 가장 먼저 자연스러운 간접화법으로 전해 주세요. "
                "'메모를 남기셨어요' 같은 딱딱한 표현은 피하고, 적힌 사실만 전하며 없는 내용을 추측해 덧붙이지 마세요."
            )
        if remaining_notes:
            note_lines = "\n".join(
                f"{index}. ({_format_family_note_speaker(note.get('author'))}) {note['content']}"
                for index, note in enumerate(remaining_notes, start=1)
            )
            delivery_guide = (
                "첫인사에 한꺼번에 몰아 말하지 말고, 대화가 이어질 때 자연스러운 틈에 하나씩 전해 주세요. "
                if greeting_notes
                else "대화 중 자연스러운 틈에 순서대로 하나씩 전해 주세요. "
            )
            base = (
                f"{base}\n\n"
                f"[가족이 남긴 메모]\n아직 어르신께 전달하지 않은 가족의 소식입니다.\n{note_lines}\n"
                f"{delivery_guide}"
                "'메모를 남기셨어요' 같은 딱딱한 표현 대신 작성자 호칭과 적힌 사실만 자연스러운 간접화법으로 전해 주세요. "
                "이전 대화 기억이나 [중요 기억·일정]의 세부 정보(일시·장소·대상 등)를 가족이 말한 것처럼 합치거나, 메모에 없는 내용을 추측해 덧붙이지 마세요."
            )
    return base


class CompanionReply(BaseModel):
    spoken_reply: str = Field(
        description="안경 스피커로 읽어줄 1~2문장 한국어 답변"
    )
    category: str = Field(
        description="MEDICATION | DAILY_TALK | EMERGENCY"
    )
    medication_taken: bool | None = Field(
        default=None,
        description="복약 대화일 때 복용 여부 (확인 True, 미복용 False, 무관 None)",
    )
    caregiver_summary: str = Field(
        description="보호자 기록용 한 줄 요약"
    )
