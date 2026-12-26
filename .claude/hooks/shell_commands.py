"""셸 명령 문자열을 "실제로 실행되는 명령" 목록으로 바꾼다.

문자열 검색과 달리 `echo "git push"`나 커밋 메시지 속 'git push'를 실행으로 보지 않는다.
전체 셸 문법이 아니라 판정에 필요한 만큼만 해석하고, 해석할 수 없으면 ParseError를 낸다.
"""
from __future__ import annotations

import os
import re
from dataclasses import dataclass, field

MAX_COMMAND_CHARS = 16_000
MAX_DEPTH = 8

KEYWORDS = {"if", "then", "elif", "else", "fi", "do", "done", "while", "until", "!", "{", "}", "time"}
SHELLS = {"bash", "sh", "zsh"}
# 뒤에 오는 명령을 그대로 실행하는 명령과, 그 명령에서 값을 따로 받는 옵션
WRAPPERS = {
    "sudo": {"-u", "-g"},
    "env": {"-u", "-C"},
    "timeout": {"-s", "-k"},
    "nice": {"-n"},
    "nohup": set(),
    "command": set(),
    "exec": set(),
    "xargs": {"-n", "-I", "-P", "-L", "-d"},
    "xvfb-run": {"-s"},
}
ASSIGNMENT = re.compile(r"[A-Za-z_]\w*=")


class ParseError(Exception):
    pass


@dataclass
class Word:
    text: str
    dynamic: bool = False  # $변수나 $(명령)이 있어 실제 값을 알 수 없음


@dataclass
class Command:
    words: list[Word] = field(default_factory=list)
    writes: list[Word] = field(default_factory=list)  # > 또는 >> 대상
    stdin: str = ""  # heredoc 본문
    before: str = ""  # 앞 명령과의 연결자. 첫 명령이면 ""
    after: str = ""  # 다음 명령과의 연결자. 마지막이면 ""
    nested: bool = False  # $(...) 안에서 실행됨
    scope: tuple = ()  # 속한 서브셸 ( ... )의 번호들
    cwd: str | None = None  # 알 수 없으면 None

    @property
    def argv(self) -> list[str]:
        return [word.text for word in self.words]

    @property
    def name(self) -> str:
        return os.path.basename(self.words[0].text) if self.words else ""

    def path(self, word: Word) -> str | None:
        """단어를 절대 경로로 바꾼다. 알 수 없으면 None."""
        text = os.path.expanduser(word.text)
        if word.dynamic:
            return None
        if os.path.isabs(text):
            return os.path.normpath(text)
        return os.path.normpath(os.path.join(self.cwd, text)) if self.cwd else None


class _Parser:
    def __init__(self, source: str, depth: int = 0):
        if len(source) > MAX_COMMAND_CHARS or depth > MAX_DEPTH:
            raise ParseError("too large")
        self.source = source
        self.depth = depth
        self.scope: tuple = ()
        self.pos = 0
        self.commands: list[Command] = []
        self.nested: list[Command] = []
        self.heredocs: list[tuple[Command, str, bool]] = []

    def parse(self, closer: str = "") -> list[Command]:
        current = Command()
        subshells: list[int] = []
        while True:
            if self.pos >= len(self.source):
                if closer or subshells or self.heredocs:
                    raise ParseError("unterminated")
                self._finish(current, "")
                break
            char = self.source[self.pos]
            if char in " \t\r":
                self.pos += 1
            elif self.source.startswith("\\\n", self.pos):
                self.pos += 2
            elif char == "#":
                end = self.source.find("\n", self.pos)
                self.pos = len(self.source) if end < 0 else end
            elif char == "\n":
                self.pos += 1
                current = self._finish(current, ";")
                self._read_heredocs()
            elif char == ")" and closer and not subshells:
                self.pos += 1
                self._finish(current, "")
                break
            elif char in "()":
                self.pos += 1
                # 서브셸의 연결 관계는 따지지 않고 종료 코드를 믿을 수 없는 ";"로 본다.
                current = self._finish(current, ";")
                if char == "(":
                    subshells.append(self.pos)
                elif subshells:
                    subshells.pop()
                else:
                    raise ParseError("unbalanced )")
                current.scope = self.scope = tuple(subshells)
            elif self._redirect(current):
                pass
            elif char in ";&|":
                operator = next(op for op in ("&&", "||", "|&", ";;", ";", "&", "|") if self.source.startswith(op, self.pos))
                self.pos += len(operator)
                current = self._finish(current, {"|&": "|", ";;": ";"}.get(operator, operator))
            else:
                current.words.append(self._word())
        return self.commands + self.nested

    def _finish(self, command: Command, operator: str) -> Command:
        if not command.words and not command.writes and not command.stdin:
            # 빈 명령(줄바꿈, 괄호)은 연결자만 합친다. "a &&\n b"는 &&로 이어진 것이다.
            if self.commands and operator and self.commands[-1].after == "":
                self.commands[-1].after = operator
            return command
        command.after = operator
        self.commands.append(command)
        return Command(before=operator, scope=self.scope)

    def _redirect(self, command: Command) -> bool:
        match = re.compile(r"\d*(<<<|<<-?|<>|>>|>\||>&|<&|>|<)|&>>?").match(self.source, self.pos)
        if not match or self.source.startswith(("<(", ">("), self.pos):
            return False
        self.pos = match.end()
        operator = match.group(1) or "&>"
        while self.source[self.pos : self.pos + 1] in (" ", "\t"):
            self.pos += 1
        start = self.pos
        target = self._word()
        if operator in ("<<", "<<-"):
            self.heredocs.append((command, target.text, operator == "<<-"))
            if self.source[start:self.pos] == "":
                raise ParseError("heredoc")
        elif operator == "<<<":
            command.stdin += target.text
        elif operator in (">", ">>", ">|", "&>") and target.text != "/dev/null":
            command.writes.append(target)
        return True

    def _read_heredocs(self) -> None:
        for command, delimiter, strip_tabs in self.heredocs:
            body = []
            while True:
                if self.pos >= len(self.source):
                    raise ParseError("unterminated heredoc")
                end = self.source.find("\n", self.pos)
                end = len(self.source) if end < 0 else end
                line = self.source[self.pos : end]
                line = line.lstrip("\t") if strip_tabs else line
                if line == delimiter:
                    self.pos = end
                    break
                body.append(line)
                self.pos = end + 1
            command.stdin += "\n".join(body)
        self.heredocs = []

    def _word(self) -> Word:
        text, dynamic = [], False
        start = self.pos
        while self.pos < len(self.source):
            char = self.source[self.pos]
            if char == "'":
                end = self.source.find("'", self.pos + 1)
                if end < 0:
                    raise ParseError("quote")
                text.append(self.source[self.pos + 1 : end])
                self.pos = end + 1
            elif char == '"':
                self.pos += 1
                while True:
                    if self.pos >= len(self.source):
                        raise ParseError("quote")
                    char = self.source[self.pos]
                    if char == '"':
                        self.pos += 1
                        break
                    if char == "\\" and self.source[self.pos + 1 : self.pos + 2] in ("$", "`", '"', "\\", "\n"):
                        text.append(self.source[self.pos + 1])
                        self.pos += 2
                    elif char in "$`":
                        dynamic = self._expansion(text) or dynamic
                    else:
                        text.append(char)
                        self.pos += 1
            elif char == "\\":
                text.append(self.source[self.pos + 1 : self.pos + 2])
                self.pos += 2
            elif char in "$`":
                dynamic = self._expansion(text) or dynamic
            elif self.source.startswith(("<(", ">("), self.pos):
                self.pos += 1
                dynamic = self._expansion(text) or dynamic
            elif char in " \t\r\n;&|()<>":
                break
            else:
                text.append(char)
                self.pos += 1
        if self.pos == start:
            raise ParseError(f"unexpected {self.source[start:start + 1]!r}")
        return Word("".join(text), dynamic)

    def _expansion(self, text: list[str]) -> bool:
        """$ 또는 ` 위치에서 확장을 읽는다. 값을 알 수 없는 확장이면 True."""
        rest = self.source
        if rest[self.pos] == "`":
            end = rest.find("`", self.pos + 1)
            if end < 0:
                raise ParseError("backquote")
            self._nest(_Parser(rest[self.pos + 1 : end], self.depth + 1).parse())
            self.pos = end + 1
            return True
        if rest.startswith("$((", self.pos):
            end = rest.find("))", self.pos)
            if end < 0:
                raise ParseError("arithmetic")
            self.pos = end + 2
            return True
        if rest.startswith("$(", self.pos) or rest[self.pos] == "(":
            inner = _Parser(rest, self.depth + 1)
            inner.pos = self.pos + (2 if rest[self.pos] == "$" else 1)
            self._nest(inner.parse(closer=")"))
            self.pos = inner.pos
            return True
        match = re.compile(r"\$(\{[^}]*\}|\w+|[?!#@*$-])").match(rest, self.pos)
        if not match:  # 글자 그대로의 $
            text.append("$")
            self.pos += 1
            return False
        text.append(match.group())
        self.pos = match.end()
        return True

    def _nest(self, commands: list[Command]) -> None:
        for command in commands:
            command.nested = True
        self.nested += commands


def _unwrap(command: Command) -> None:
    """맨 앞의 키워드, 변수 대입, sudo 같은 래퍼를 떼어 실제 명령이 앞에 오게 한다."""
    words = command.words
    while words:
        if words[0].text in KEYWORDS or ASSIGNMENT.match(words[0].text):
            words.pop(0)
            continue
        name = os.path.basename(words[0].text)
        if name not in WRAPPERS:
            return
        words.pop(0)
        while words and words[0].text.startswith("-"):
            if words.pop(0).text in WRAPPERS[name] and words:
                words.pop(0)
        if name == "timeout" and words:
            words.pop(0)


def parse(source: str, cwd: str | None, depth: int = 0) -> list[Command]:
    """실행 순서대로 명령을 돌려준다. `cd`를 따라가며 각 명령의 작업 폴더도 채운다."""
    result = []
    folders = {(): cwd}  # 서브셸 안의 cd는 밖에 영향을 주지 않는다.
    for command in _Parser(source, depth).parse():
        _unwrap(command)
        scope = () if command.nested else command.scope
        if scope not in folders:
            parent = scope
            while parent not in folders:
                parent = parent[:-1]
            folders[scope] = folders[parent]
        cwd = command.cwd = folders[scope]
        if command.name == "case":
            raise ParseError("case")
        if command.name in ("cd", "pushd") and not command.nested:
            target = next((word for word in command.words[1:] if word.text != "--"), Word("~"))
            cwd = folders[scope] = command.path(target)
        script = _inline_script(command)
        if script is None:
            result.append(command)
            continue
        inner = parse(script, cwd, depth + 1)
        for item in inner:
            item.nested = item.nested or command.nested
        if inner:
            inner[0].before = inner[0].before or command.before
            inner[-1].after = inner[-1].after or command.after
        result += inner
    return result


def _inline_script(command: Command) -> str | None:
    """`bash -c "..."`, `bash <<EOF`, `eval "..."`가 실행하는 스크립트."""
    if command.name == "eval":
        return " ".join(command.argv[1:])
    if command.name not in SHELLS:
        return None
    for index, word in enumerate(command.argv[1:], start=1):
        if re.fullmatch(r"-\w*c", word):
            return command.argv[index + 1] if index + 1 < len(command.words) else None
    has_script_file = any(not word.startswith("-") for word in command.argv[1:])
    return command.stdin if command.stdin and not has_script_file else None
