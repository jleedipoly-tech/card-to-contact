# 홈페이지 배포 페이지

`https://lnkdesigngroup.com/tools/card-to-contact/` 의 원본입니다.
NAS `/volume1/render_edit/_gateway/html/site/tools/card-to-contact/index.html` 에 그대로 올립니다.

- iPhone 단축어를 고쳐 iCloud 링크가 바뀌면 `index.html` 의 `const IOS = {...}` (url·version·updated)만 바꿉니다.
  iPhone QR은 `?go=ios`(이 페이지)를 가리키므로 다시 만들 필요가 없습니다.
- Android는 릴리스만 올리면 고정 링크 `releases/latest/download/card-to-contact.apk` 가 최신을 가리킵니다.
