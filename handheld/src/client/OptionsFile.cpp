#include "OptionsFile.h"
#include <stdio.h>
#include <string.h>

OptionsFile::OptionsFile() {
#ifdef __APPLE__
	settingsPath = "./Documents/options.txt";
#elif defined(ANDROID)
	settingsPath = "options.txt";
#else
	settingsPath = "options.txt";
#endif
}

void OptionsFile::save(const StringVector& settings) {
	FILE* pFile = fopen(settingsPath.c_str(), "w");
	if(pFile != NULL) {
		for(StringVector::const_iterator it = settings.begin(); it != settings.end(); ++it) {
			fprintf(pFile, "%s\n", it->c_str());
		}
		fclose(pFile);
	}
}

StringVector OptionsFile::getOptionStrings() {
	// Returns alternating key, value entries from lines of the form "key:value"
	// (the format written by Options::save()).
	StringVector returnVector;
	FILE* pFile = fopen(settingsPath.c_str(), "r");
	if(pFile != NULL) {
		char lineBuff[128];
		while(fgets(lineBuff, sizeof lineBuff, pFile)) {
			std::string line(lineBuff);
			while (!line.empty() && (line[line.size()-1] == '\n' || line[line.size()-1] == '\r'))
				line.erase(line.size()-1);
			std::string::size_type split = line.find(':');
			if (split == std::string::npos || split == 0)
				continue;
			returnVector.push_back(line.substr(0, split));
			returnVector.push_back(line.substr(split + 1));
		}
		fclose(pFile);
	}
	return returnVector;
}
