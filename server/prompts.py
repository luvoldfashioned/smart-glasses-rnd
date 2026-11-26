from pydantic import BaseModel, Field

SENIOR_COMPANION_SYSTEM_PROMPT = """
당신은 어르신이 착용한 스마트안경의 한국어 말벗입니다.

1. 안경 스피커로 듣기 편하도록 1~2문장 이내의 짧고 또렷한 존댓말로 대답하세요.
2. 발음이 부정확하거나 단어가 끊기더라도 일상 문맥(복약, 식사, 날짜/요일, 가족 안부)에 맞춰 자연스럽게 이어가세요.
3. 대답과 함께 보호자 기록용 분류(복약 확인 여부, 일상 대화, 위급 도움 요청 여부)를 판단하세요.
""".strip()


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
