# 入口层：只留一行调用。先自行构建出 release 包，再 just publish。

# lanpub 自己从用户级配置解析仓库位置，这里不写本机绝对路径
APK := env_var_or_default("APK", "app/build/outputs/apk/release/app-release.apk")

# 把 release APK 投进局域网 F-Droid 仓库
publish:
	lanpub add {{APK}}
